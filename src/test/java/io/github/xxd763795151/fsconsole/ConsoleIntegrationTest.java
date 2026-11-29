package io.github.xxd763795151.fsconsole;

import io.github.xxd763795151.fsconsole.sim.SimulatedFreeSwitch;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 端到端：真实 Spring Boot（随机端口、临时 H2）+ 模拟 FreeSWITCH。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ConsoleIntegrationTest {

    static SimulatedFreeSwitch sim;
    static Path dataDir;
    static long nodeId;
    /** 不含任何节点的分组，用于验证按分组过滤后的空范围。 */
    static long emptyGroupId;
    static Client admin;

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws Exception {
        dataDir = Files.createTempDirectory("fsconsole-it");
        sim = SimulatedFreeSwitch.start("ClueCon");
        registry.add("fsconsole.data-dir", () -> dataDir.toString());
        registry.add("fsconsole.log-dir", () -> dataDir.resolve("logs").toString());
        registry.add("fsconsole.security.init-admin-password", () -> "Admin12345");
    }

    @BeforeAll
    static void init() {
    }

    @AfterAll
    static void shutdown() {
        if (sim != null) {
            sim.close();
        }
    }

    /** 带 Cookie 与 CSRF 的 HTTP 客户端。 */
    final class Client {
        final CookieManager cookies = new CookieManager();
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).connectTimeout(Duration.ofSeconds(5)).build();

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(HttpCookie::getValue).findFirst().orElse("");
        }

        Resp call(String method, String path, Object body) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api" + path))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", xsrf());
            String payload = body == null ? "" : json.writeValueAsString(body);
            b.method(method, body == null && method.equals("GET") ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(payload));
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new Resp(r.statusCode(), r.body().isEmpty() ? null : json.readTree(r.body()));
        }

        Resp get(String path) throws Exception {
            return call("GET", path, null);
        }

        Resp post(String path, Object body) throws Exception {
            return call("POST", path, body == null ? java.util.Map.of() : body);
        }

        Resp login(String user, String password) throws Exception {
            get("/auth/csrf");
            return post("/auth/login", java.util.Map.of("username", user, "password", password));
        }
    }

    record Resp(int status, JsonNode body) {
        JsonNode data() {
            return body.path("data");
        }
    }

    static void await(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).as("condition within " + timeout).isTrue();
    }

    @Test
    @Order(1)
    void loginRequiresPasswordChange() throws Exception {
        Client c = new Client();
        assertThat(c.get("/nodes").status()).isEqualTo(401);
        assertThat(c.login("admin", "wrong").status()).isEqualTo(401);
        Resp login = c.login("admin", "Admin12345");
        assertThat(login.status()).isEqualTo(200);
        assertThat(login.data().path("mustChangePassword").asBoolean()).isTrue();
        assertThat(c.get("/nodes").body().path("code").asInt()).isEqualTo(4031);
        // 缺少 CSRF 头的写请求被拒绝
        HttpRequest noCsrf = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/password"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        assertThat(c.http.send(noCsrf, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        assertThat(c.post("/auth/password", java.util.Map.of("oldPassword", "Admin12345", "newPassword", "Admin123456"))
                .status()).isEqualTo(200);
        assertThat(c.get("/nodes").status()).isEqualTo(200);
        admin = c;
    }

    @Test
    @Order(2)
    void connectionTestAndNodeOnboarding() throws Exception {
        Resp bad = admin.post("/nodes/test", java.util.Map.of("host", "127.0.0.1", "port", sim.port(), "password", "nope"));
        assertThat(bad.data().path("success").asBoolean()).isFalse();
        assertThat(bad.data().path("steps").get(1).path("message").asString()).contains("密码错误");

        Resp ok = admin.post("/nodes/test", java.util.Map.of("host", "127.0.0.1", "port", sim.port(), "password", "ClueCon"));
        assertThat(ok.data().path("success").asBoolean()).as(ok.body().toString()).isTrue();
        assertThat(ok.data().path("version").asString()).contains("1.10.12");

        Resp created = admin.post("/nodes", java.util.Map.of("name", "sim-1", "host", "127.0.0.1", "port", sim.port(),
                "password", "ClueCon", "tags", List.of("test")));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        nodeId = created.data().asLong();

        await(() -> state().equals("ONLINE"), Duration.ofSeconds(10));
        // 采集任务填充运行态缓存（重连后立即补采）
        await(() -> {
            JsonNode rt = node().path("runtime");
            return rt.path("channels").asInt(-1) >= 0 && rt.path("status").path("maxSessions").asInt() == 1000
                    && rt.path("gatewayTotal").asInt() == 2 && rt.path("modules").isArray();
        }, Duration.ofSeconds(10));
        JsonNode rt = node().path("runtime");
        assertThat(rt.path("profiles").size()).isEqualTo(2);
        // NOREG 不算异常
        assertThat(rt.path("gatewayAbnormal").asInt()).isZero();
        // 节点密码不出现在任何接口返回中
        assertThat(admin.get("/nodes/" + nodeId).body().toString()).doesNotContain("ClueCon");

        Resp dash = admin.get("/dashboard");
        assertThat(dash.data().path("online").asInt()).isEqualTo(1);
        assertThat(dash.data().path("channels").asInt()).isEqualTo(sim.channelIds().size());
    }

    private String state() {
        try {
            return node().path("runtime").path("connection").path("state").asString();
        } catch (Exception e) {
            return "";
        }
    }

    private JsonNode node() {
        try {
            return admin.get("/nodes/" + nodeId).data();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @Order(3)
    void dashboardSummarizesRuntimeAndScope() throws Exception {
        Resp resp = admin.get("/dashboard");
        assertThat(resp.status()).as(resp.body().toString()).isEqualTo(200);
        JsonNode d = resp.data();
        JsonNode rt = node().path("runtime");
        assertThat(d.path("total").asInt()).isEqualTo(1);
        assertThat(d.path("offline").asInt()).isZero();
        assertThat(d.path("disabled").asInt()).isZero();
        assertThat(d.path("calls").asInt()).isEqualTo(rt.path("calls").asInt());
        assertThat(d.path("sps").asInt()).isEqualTo(rt.path("status").path("sps").asInt());
        assertThat(d.path("gatewayTotal").asInt()).isEqualTo(2);
        assertThat(d.path("gatewayAbnormal").asInt()).isZero();

        JsonNode row = d.path("nodes").get(0);
        assertThat(d.path("nodes").size()).isEqualTo(1);
        assertThat(row.path("id").asLong()).isEqualTo(nodeId);
        assertThat(row.path("name").asString()).isEqualTo("sim-1");
        assertThat(row.path("port").asInt()).isEqualTo(sim.port());
        assertThat(row.path("enabled").asBoolean()).isTrue();
        assertThat(row.path("runtime").path("connection").path("state").asString()).isEqualTo("ONLINE");

        // 工作台固定展示最近 1 小时、1 分钟粒度的趋势
        JsonNode trend = d.path("trend");
        assertThat(trend.path("range").asString()).isEqualTo("H1");
        assertThat(trend.path("bucketMs").asLong()).isEqualTo(60_000);
        assertThat(trend.path("nodeCount").asInt()).isEqualTo(1);
        assertThat(trend.path("points").size()).isBetween(60, 61);
        // 管理员有 audit:view，返回最近操作
        assertThat(d.path("recentOperations").isArray()).isTrue();

        assertThat(admin.get("/dashboard?nodeId=" + nodeId).data().path("total").asInt()).isEqualTo(1);
        assertThat(admin.get("/dashboard?nodeId=999999").status()).isEqualTo(404);

        emptyGroupId = admin.post("/node-groups", java.util.Map.of("name", "dashboard-empty-group")).data().asLong();
        JsonNode empty = admin.get("/dashboard?groupId=" + emptyGroupId).data();
        assertThat(empty.path("total").asInt()).isZero();
        assertThat(empty.path("online").asInt()).isZero();
        assertThat(empty.path("channels").asInt()).isZero();
        assertThat(empty.path("nodes").size()).isZero();
        assertThat(empty.path("trend").path("nodeCount").asInt()).isZero();
    }

    @Test
    @Order(4)
    void dashboardDoesNotHitFreeswitch() throws Exception {
        int before = sim.apiCount();
        for (int i = 0; i < 20; i++) {
            assertThat(admin.get("/dashboard").status()).isEqualTo(200);
            assertThat(admin.get("/nodes").status()).isEqualTo(200);
        }
        // 只允许后台采集产生的少量命令
        assertThat(sim.apiCount() - before).isLessThan(8);
    }

    @Test
    @Order(5)
    void channelListIsCoalescedAndCached() throws Exception {
        int before = (int) sim.received().stream().filter(l -> l.contains("show channels as json")).count();
        List<CompletableFuture<Resp>> futures = new CopyOnWriteArrayList<>();
        for (int i = 0; i < 10; i++) {
            futures.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return admin.get("/calls/channels");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
        }
        for (CompletableFuture<Resp> f : futures) {
            assertThat(f.join().data().path("rows").size()).isEqualTo(sim.channelIds().size());
        }
        long after = sim.received().stream().filter(l -> l.contains("show channels as json")).count();
        assertThat(after - before).isLessThanOrEqualTo(2);
    }

    @Test
    @Order(6)
    void channelDetailAndHangupWithConfirmation() throws Exception {
        String uuid = sim.channelIds().iterator().next();
        Resp detail = admin.get("/calls/" + nodeId + "/" + uuid);
        assertThat(detail.data().path("callerNumber").asString()).startsWith("1000");
        // 密码类变量脱敏
        assertThat(detail.data().path("variables").path("sip_auth_password").asString()).isEqualTo("******");

        Resp locate = admin.get("/calls/locate?uuid=" + uuid);
        assertThat(locate.data().get(0).asLong()).isEqualTo(nodeId);

        Resp unconfirmed = admin.post("/calls/" + nodeId + "/" + uuid + "/hangup", java.util.Map.of());
        assertThat(unconfirmed.status()).isEqualTo(428);
        assertThat(unconfirmed.data().path("operation").asString()).isEqualTo("uuid_kill " + uuid);
        assertThat(sim.channelIds()).contains(uuid);

        Resp confirmed = admin.post("/calls/" + nodeId + "/" + uuid + "/hangup", java.util.Map.of("confirmed", true));
        assertThat(confirmed.status()).as(confirmed.body().toString()).isEqualTo(200);
        assertThat(sim.channelIds()).doesNotContain(uuid);

        Resp audits = admin.get("/audits?opType=CALL_HANGUP");
        assertThat(audits.data().path("total").asInt()).isEqualTo(1);
        assertThat(audits.data().path("records").get(0).path("target").asString()).isEqualTo(uuid);

        Resp invalid = admin.post("/calls/" + nodeId + "/not-a-uuid/hangup", java.util.Map.of("confirmed", true));
        assertThat(invalid.status()).isEqualTo(400);
    }

    @Test
    @Order(7)
    void setvarIsLimitedToWhitelist() throws Exception {
        String uuid = sim.channelIds().iterator().next();
        Resp denied = admin.post("/calls/" + nodeId + "/" + uuid + "/setvar",
                java.util.Map.of("name", "absolute_codec_string", "value", "PCMU", "confirmed", true));
        assertThat(denied.status()).isEqualTo(403);
        Resp ok = admin.post("/calls/" + nodeId + "/" + uuid + "/setvar",
                java.util.Map.of("name", "hangup_after_bridge", "value", "false", "confirmed", true));
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
    }

    @Test
    @Order(8)
    void consoleRiskControlAndBgapi() throws Exception {
        Resp status = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "status"));
        assertThat(status.data().path("status").asString()).isEqualTo("SUCCESS");
        assertThat(status.data().path("output").asString()).contains("is ready");

        // 无参数的 loglevel 也会修改运行态，必须确认；命令库不能再推荐它作为查询。
        assertThat(admin.get("/console/catalog").data().toString()).doesNotContain("fsctl loglevel");
        long logLevelCommands = sim.received().stream().filter(l -> l.contains("fsctl loglevel")).count();
        Resp logLevelConfirm = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "fsctl loglevel"));
        assertThat(logLevelConfirm.status()).isEqualTo(428);
        assertThat(logLevelConfirm.data().path("reason").asString()).contains("并非只读查询");
        assertThat(sim.received().stream().filter(l -> l.contains("fsctl loglevel")).count()).isEqualTo(logLevelCommands);
        try {
            Resp disabled = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "fsctl loglevel", "confirmed", true));
            assertThat(disabled.data().path("output").asString()).contains("DISABLE [-1]");
            assertThat(sim.coreLogLevel()).isEqualTo(-1);
        } finally {
            Resp restored = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "fsctl loglevel debug", "confirmed", true));
            assertThat(restored.data().path("output").asString()).contains("DEBUG [7]");
        }

        Resp forbidden = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "system rm -rf /"));
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(sim.received()).noneMatch(l -> l.contains("system"));

        Resp injection = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "status\nexit"));
        assertThat(injection.status()).isEqualTo(403);

        Resp needsConfirm = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "reloadxml"));
        assertThat(needsConfirm.status()).isEqualTo(428);
        Resp reload = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "reloadxml", "confirmed", true));
        assertThat(reload.data().path("status").asString()).isEqualTo("SUCCESS");

        Resp bg = admin.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "bgapi status"));
        assertThat(bg.data().path("status").asString()).isEqualTo("SUBMITTED");
        String jobUuid = bg.data().path("jobUuid").asString();
        assertThat(jobUuid).isNotBlank();
        await(() -> {
            try {
                return admin.get("/console/jobs/" + jobUuid).data().path("status").asString().equals("SUCCESS");
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(5));
        assertThat(admin.get("/console/jobs/" + jobUuid).data().path("output").asString()).contains("is ready");

        Resp template = admin.post("/console/template", java.util.Map.of("nodeId", nodeId, "templateId", "uuid_dump",
                "params", java.util.Map.of("uuid", "bad uuid")));
        assertThat(template.status()).isEqualTo(400);

        Resp history = admin.get("/console/history");
        assertThat(history.data().path("total").asInt()).isGreaterThanOrEqualTo(4);
    }

    @Test
    @Order(9)
    void sipAndModuleQueries() throws Exception {
        Resp profiles = admin.get("/sip/profiles?refresh=true");
        assertThat(profiles.data().path("rows").size()).isEqualTo(2);
        Resp profile = admin.get("/sip/profiles/" + nodeId + "/internal");
        assertThat(profile.data().path("sip-port").asString()).isEqualTo("5060");
        Resp gateways = admin.get("/sip/gateways?profile=external");
        assertThat(gateways.data().path("rows").size()).isEqualTo(2);
        Resp gw = admin.get("/sip/gateways/" + nodeId + "/gw1?profile=external");
        assertThat(gw.data().path("fields").path("password").asString()).isEqualTo("******");
        Resp wrongProfile = admin.get("/sip/gateways/" + nodeId + "/gw1?profile=internal");
        assertThat(wrongProfile.status()).isEqualTo(404);
        Resp regs = admin.get("/sip/registrations?user=1000");
        assertThat(regs.data().path("rows").size()).isEqualTo(1);
        assertThat(regs.data().path("rows").get(0).path("registration").path("expiresInSeconds").asInt()).isEqualTo(3540);
        Resp modules = admin.get("/modules/" + nodeId);
        assertThat(modules.data().path("modules").size()).isEqualTo(5);
    }

    @Test
    @Order(10)
    void moduleListIsParsedAndCached() throws Exception {
        Resp fresh = admin.get("/modules/" + nodeId + "?refresh=true");
        assertThat(fresh.status()).as(fresh.body().toString()).isEqualTo(200);
        JsonNode data = fresh.data();
        assertThat(data.path("nodeId").asLong()).isEqualTo(nodeId);
        assertThat(data.path("nodeName").asString()).isEqualTo("sim-1");
        assertThat(data.path("cached").asBoolean()).isFalse();
        assertThat(data.path("fetchedAt").asString()).isNotBlank();

        // 按 ikey 合并、排序：mod_sofia 的 api 与 endpoint 两个接口归为一个模块
        JsonNode list = data.path("modules");
        assertThat(list.get(0).path("name").asString()).isEqualTo("mod_commands");
        assertThat(list.get(1).path("name").asString()).isEqualTo("mod_dptools");
        assertThat(list.get(2).path("name").asString()).isEqualTo("mod_event_socket");
        JsonNode sofia = list.get(3);
        assertThat(sofia.path("name").asString()).isEqualTo("mod_sofia");
        assertThat(sofia.path("filename").asString()).isEqualTo("/usr/lib/freeswitch/mod/mod_sofia.so");
        assertThat(sofia.path("interfaceCount").asInt()).isEqualTo(2);
        assertThat(sofia.path("types").toString()).isEqualTo("[\"api\",\"endpoint\"]");
        assertThat(sofia.path("interfaces").toString()).isEqualTo("[\"api:sofia\",\"endpoint:sofia\"]");

        // 不刷新时命中调度中心缓存
        assertThat(admin.get("/modules/" + nodeId).data().path("cached").asBoolean()).isTrue();
        assertThat(admin.get("/modules/999999").status()).isEqualTo(404);
    }

    @Test
    @Order(11)
    void readOnlyUserAndNodeScope() throws Exception {
        JsonNode roles = admin.get("/roles").data();
        long readOnly = 0;
        for (JsonNode r : roles) {
            if (r.path("code").asString().equals("READ_ONLY")) {
                readOnly = r.path("id").asLong();
            }
        }
        Resp created = admin.post("/users", java.util.Map.of("username", "viewer", "password", "Viewer12345",
                "roleIds", List.of(readOnly)));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);

        Client viewer = new Client();
        viewer.login("viewer", "Viewer12345");
        viewer.post("/auth/password", java.util.Map.of("oldPassword", "Viewer12345", "newPassword", "Viewer123456"));
        assertThat(viewer.get("/calls/channels").status()).isEqualTo(200);
        String uuid = sim.channelIds().iterator().next();
        assertThat(viewer.post("/calls/" + nodeId + "/" + uuid + "/hangup", java.util.Map.of("confirmed", true)).status())
                .isEqualTo(403);
        assertThat(viewer.post("/console/execute", java.util.Map.of("nodeId", nodeId, "command", "status")).status())
                .isEqualTo(403);
        assertThat(viewer.get("/users").status()).isEqualTo(403);
        assertThat(sim.channelIds()).contains(uuid);
        // 只读角色可看工作台、监控与模块，但没有 audit:view，不返回最近操作
        Resp viewerDash = viewer.get("/dashboard");
        assertThat(viewerDash.status()).isEqualTo(200);
        assertThat(viewerDash.data().path("total").asInt()).isEqualTo(1);
        assertThat(viewerDash.data().path("recentOperations").isNull()).isTrue();
        assertThat(viewer.get("/monitor/trend").status()).isEqualTo(200);
        assertThat(viewer.get("/modules/" + nodeId).status()).isEqualTo(200);

        // 限定节点范围的角色看不到未授权节点
        Resp group = admin.post("/node-groups", java.util.Map.of("name", "empty-group"));
        Resp role = admin.post("/roles", java.util.Map.of("code", "SCOPED", "name", "受限只读", "allNodes", false,
                "groupIds", List.of(group.data().asLong()), "permissions", List.of("node:view", "call:view")));
        assertThat(role.status()).as(role.body().toString()).isEqualTo(200);
        admin.post("/users", java.util.Map.of("username", "scoped", "password", "Scoped12345", "roleIds", List.of(role.data().asLong())));
        Client scoped = new Client();
        scoped.login("scoped", "Scoped12345");
        scoped.post("/auth/password", java.util.Map.of("oldPassword", "Scoped12345", "newPassword", "Scoped123456"));
        assertThat(scoped.get("/nodes").data().size()).isZero();
        assertThat(scoped.get("/nodes/" + nodeId).status()).isEqualTo(403);
        assertThat(scoped.get("/calls/channels?nodeId=" + nodeId).status()).isEqualTo(403);
        // 未授予 dashboard:view / monitor:view / module:view
        assertThat(scoped.get("/dashboard").status()).isEqualTo(403);
        assertThat(scoped.get("/monitor/trend").status()).isEqualTo(403);
        assertThat(scoped.get("/modules/" + nodeId).status()).isEqualTo(403);
    }

    @Test
    @Order(12)
    void liveLogOverWebSocket() throws Exception {
        long logLevelCommands = sim.received().stream().filter(l -> l.contains("fsctl loglevel")).count();
        int coreLevel = sim.coreLogLevel();
        List<String> messages = new CopyOnWriteArrayList<>();
        String cookie = admin.cookies.getCookieStore().getCookies().stream()
                .map(c -> c.getName() + "=" + c.getValue()).reduce((a, b) -> a + "; " + b).orElse("");
        WebSocket ws = admin.http.newWebSocketBuilder()
                .header("Cookie", cookie)
                .header("Origin", "http://localhost:" + port)
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), new WebSocket.Listener() {
                    final StringBuilder buf = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        buf.append(data);
                        if (last) {
                            messages.add(buf.toString());
                            buf.setLength(0);
                        }
                        webSocket.request(1);
                        return null;
                    }
                }).join();
        ws.sendText("{\"type\":\"subscribe-log\",\"nodeId\":" + nodeId + ",\"level\":\"DEBUG\"}", true).join();
        await(() -> messages.stream().anyMatch(m -> m.contains("\"type\":\"log\"") && m.contains("\"lines\":[{")),
                Duration.ofSeconds(10));
        // 日志中的密码被脱敏
        await(() -> messages.stream().anyMatch(m -> m.contains("password=******")), Duration.ofSeconds(10));
        assertThat(messages).noneMatch(m -> m.contains("abc123"));
        await(() -> messages.stream().anyMatch(m -> m.contains("\"type\":\"log-subscribed\"")), Duration.ofSeconds(5));
        assertThat(messages).noneMatch(m -> m.contains("coreLogLevel"));
        assertThat(sim.received().stream().filter(l -> l.contains("fsctl loglevel")).count()).isEqualTo(logLevelCommands);
        assertThat(sim.coreLogLevel()).isEqualTo(coreLevel);
        ws.sendText("{\"type\":\"unsubscribe-log\",\"nodeId\":" + nodeId + "}", true).join();
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").join();
    }

    @Test
    @Order(13)
    void reconnectsAfterConnectionLoss() throws Exception {
        sim.dropAllConnections();
        await(() -> !state().equals("ONLINE"), Duration.ofSeconds(5));
        await(() -> state().equals("ONLINE"), Duration.ofSeconds(15));
        JsonNode logs = admin.get("/nodes/" + nodeId + "/conn-logs").data();
        assertThat(logs.toString()).contains("RECONNECTING");
    }

    @Test
    @Order(14)
    void nodeListFiltersAndSorts() throws Exception {
        // 临时加一个已禁用节点：名称、主机、描述、标签、状态都与 sim-1 不同，便于区分过滤与排序结果
        Resp created = admin.post("/nodes", java.util.Map.of("name", "aaa-standby", "description", "Standby node",
                "host", "10.0.0.9", "port", 8021, "password", "ClueCon", "enabled", false, "tags", List.of("backup")));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        long standbyId = created.data().asLong();
        await(() -> names("/nodes?status=DISABLED").equals(List.of("aaa-standby")), Duration.ofSeconds(5));
        // 上一步重连会清空运行态，等 sim-1 重新采集到计数与运行时长，排序断言才有区分度
        await(() -> {
            JsonNode rt = node().path("runtime");
            return rt.path("channels").isNumber() && rt.path("calls").isNumber()
                    && rt.path("status").path("uptimeSeconds").isNumber();
        }, Duration.ofSeconds(10));
        try {
            // 默认按 id 升序；order 不区分大小写；未知 sort 回退到 id
            assertThat(names("/nodes")).containsExactly("sim-1", "aaa-standby");
            assertThat(names("/nodes?order=desc")).containsExactly("aaa-standby", "sim-1");
            assertThat(names("/nodes?sort=unknown")).containsExactly("sim-1", "aaa-standby");
            assertThat(names("/nodes?sort=name")).containsExactly("aaa-standby", "sim-1");
            assertThat(names("/nodes?sort=name&order=DESC")).containsExactly("sim-1", "aaa-standby");
            assertThat(names("/nodes?sort=host")).containsExactly("aaa-standby", "sim-1");
            // 没有运行态数据的节点按 -1 参与排序。用升序断言：若取值相同，稳定排序会保持 id 顺序，结果与预期相反
            assertThat(names("/nodes?sort=channels")).containsExactly("aaa-standby", "sim-1");
            assertThat(names("/nodes?sort=calls")).containsExactly("aaa-standby", "sim-1");
            assertThat(names("/nodes?sort=uptime")).containsExactly("aaa-standby", "sim-1");
            assertThat(names("/nodes?sort=uptime&order=desc")).containsExactly("sim-1", "aaa-standby");
            // 按状态枚举顺序：DISABLED 在 ONLINE 之前
            assertThat(names("/nodes?sort=state")).containsExactly("aaa-standby", "sim-1");

            // keyword：忽略大小写与首尾空格，匹配名称 / 主机 / 描述
            assertThat(names("/nodes?keyword=%20SIM-1%20")).containsExactly("sim-1");
            assertThat(names("/nodes?keyword=10.0.0")).containsExactly("aaa-standby");
            assertThat(names("/nodes?keyword=STANDBY%20NODE")).containsExactly("aaa-standby");
            assertThat(names("/nodes?keyword=nomatch")).isEmpty();

            // tag 精确匹配
            assertThat(names("/nodes?tag=test")).containsExactly("sim-1");
            assertThat(names("/nodes?tag=backup")).containsExactly("aaa-standby");
            assertThat(names("/nodes?tag=Test")).isEmpty();

            // status：连接状态名（不区分大小写）或 ONLINE_ONLY / OFFLINE_ONLY
            assertThat(names("/nodes?status=ONLINE_ONLY")).containsExactly("sim-1");
            assertThat(names("/nodes?status=OFFLINE_ONLY")).containsExactly("aaa-standby");
            assertThat(names("/nodes?status=online")).containsExactly("sim-1");
            assertThat(names("/nodes?status=AUTH_FAILED")).isEmpty();

            // 组合条件与分组范围
            assertThat(names("/nodes?keyword=1&sort=name&order=desc")).containsExactly("sim-1", "aaa-standby");
            assertThat(names("/nodes?keyword=1&status=OFFLINE_ONLY")).containsExactly("aaa-standby");
            assertThat(names("/nodes?tag=test&groupId=" + emptyGroupId)).isEmpty();
        } finally {
            admin.call("DELETE", "/nodes/" + standbyId, null);
        }
    }

    /** 节点列表接口返回的节点名称（保持顺序）。 */
    private List<String> names(String path) {
        try {
            Resp r = admin.get(path);
            assertThat(r.status()).as(path + " " + r.body()).isEqualTo(200);
            List<String> names = new ArrayList<>();
            r.data().forEach(v -> names.add(v.path("node").path("name").asString()));
            return names;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    io.github.xxd763795151.fsconsole.collector.MetricSampleMapper metricMapper;

    @Test
    @Order(15)
    void trendAggregatesForAllRanges() throws Exception {
        long now = System.currentTimeMillis() / 60_000 * 60_000;
        // 同一 5 分钟桶内两条样本（取均值 / 峰值），以及 2 小时前、2 天前各一条
        long bucket5 = (now - 10 * 60_000) / 300_000 * 300_000;
        insertSample(bucket5, 10, 12);
        insertSample(bucket5 + 60_000, 20, 25);
        insertSample(now - 2 * 3600_000L, 30, 30);
        insertSample(now - 2 * 86400_000L, 40, 40);

        for (String range : List.of("1h", "24h", "7d")) {
            Resp r = admin.get("/monitor/trend?range=" + range);
            assertThat(r.status()).as(range + " " + r.body()).isEqualTo(200);
            assertThat(r.data().path("points").size()).isGreaterThan(0);
        }
        JsonNode day = admin.get("/monitor/trend?range=24h").data().path("points");
        JsonNode p5 = null;
        for (JsonNode p : day) {
            if (p.path("time").asLong() == bucket5) {
                p5 = p;
            }
        }
        assertThat(p5).isNotNull();
        assertThat(p5.path("channels").asDouble()).isEqualTo(15.0);
        assertThat(p5.path("channelsMax").asInt()).isEqualTo(25);
        assertThat(p5.path("calls").asDouble()).isEqualTo(7.5);
        assertThat(p5.path("sps").asDouble()).isEqualTo(1.0);
        assertThat(p5.path("spsMax").asInt()).isEqualTo(2);
        assertThat(p5.path("onlineNodes").asDouble()).isEqualTo(1.0);
        assertThat(p5.path("reconnects").asInt()).isZero();
        // 样本未写入的列保持 null，不被当作 0
        assertThat(p5.path("maxSessions").isNull()).isTrue();
        assertThat(p5.path("gatewayDown").isNull()).isTrue();
        assertThat(p5.path("apiLatencyMs").isNull()).isTrue();
        boolean twoHoursAgo = false;
        for (JsonNode p : day) {
            twoHoursAgo |= p.path("channelsMax").asInt() == 30;
        }
        assertThat(twoHoursAgo).isTrue();
        boolean twoDaysAgo = false;
        for (JsonNode p : admin.get("/monitor/trend?range=7d").data().path("points")) {
            twoDaysAgo |= p.path("channelsMax").asInt() == 40;
        }
        assertThat(twoDaysAgo).isTrue();

        JsonNode meta = admin.get("/monitor/trend?range=24h&nodeId=" + nodeId).data();
        assertThat(meta.path("range").asString()).isEqualTo("H24");
        assertThat(meta.path("bucketMs").asLong()).isEqualTo(300_000);
        assertThat(meta.path("nodeCount").asInt()).isEqualTo(1);
        assertThat(admin.get("/monitor/trend?range=30d").status()).isEqualTo(400);
        assertThat(admin.get("/monitor/trend?nodeId=999999").status()).isEqualTo(404);

        // 空范围仍返回完整时间轴，但各点无数据
        JsonNode empty = admin.get("/monitor/trend?range=1h&groupId=" + emptyGroupId).data();
        assertThat(empty.path("nodeCount").asInt()).isZero();
        assertThat(empty.path("points").size()).isBetween(60, 61);
        for (JsonNode p : empty.path("points")) {
            assertThat(p.path("channels").isNull()).isTrue();
        }
    }

    private void insertSample(long time, int channels, int channelsMax) {
        io.github.xxd763795151.fsconsole.collector.MetricSampleEntity s = new io.github.xxd763795151.fsconsole.collector.MetricSampleEntity();
        s.setNodeId(nodeId);
        s.setSampleTime(time);
        s.setOnline(true);
        s.setChannels(channels);
        s.setChannelsMax(channelsMax);
        s.setCalls(channels / 2);
        s.setSps(1);
        s.setSpsMax(2);
        s.setReconnects(0);
        metricMapper.insert(s);
    }

    // ------------------------------------------------------------------ SIP 终端测试

    /** 注册列表中的一条记录作为测试目标。 */
    private java.util.Map<String, Object> target(String user, String callId) throws Exception {
        // user 为 null 时不过滤（FreeSWITCH 的过滤串只匹配 Contact）
        Resp resp = admin.get("/sip/registrations?nodeId=" + nodeId + "&profile=internal&refresh=true"
                + (user == null ? "" : "&user=" + user));
        JsonNode rows = resp.data().path("rows");
        for (JsonNode row : rows) {
            JsonNode r = row.path("registration");
            if (r.path("callId").asString().equals(callId)) {
                return java.util.Map.of("nodeId", row.path("nodeId").asLong(), "profile", r.path("profile").asString(),
                        "user", r.path("user").asString(), "callId", callId, "contact", r.path("contact").asString());
            }
        }
        throw new AssertionError("registration not found: " + callId + " in " + resp.body());
    }

    private static java.util.Map<String, Object> body(Object... kv) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        m.putIfAbsent("requestId", java.util.UUID.randomUUID().toString());
        return m;
    }

    private JsonNode task(long id) {
        try {
            return admin.get("/sip/tests/" + id).data();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode awaitFinished(long id) throws InterruptedException {
        await(() -> !task(id).path("result").isNull(), Duration.ofSeconds(10));
        return task(id);
    }

    private long originates() {
        return sim.received().stream().filter(l -> l.contains("originate ")).count();
    }

    @Test
    @Order(20)
    void playbackTestCallsContactAndCountsPlays() throws Exception {
        java.util.Map<String, Object> target = target("1000", "reg-1000");
        long before = originates();
        java.util.Map<String, Object> req = body("target", target, "audio", "/usr/share/freeswitch/sounds/test.wav",
                "loops", 3);
        Resp unconfirmed = admin.post("/sip/tests/playback", req);
        assertThat(unconfirmed.status()).as(unconfirmed.body().toString()).isEqualTo(428);
        assertThat(originates()).isEqualTo(before);

        req.put("confirmed", true);
        Resp submitted = admin.post("/sip/tests/playback", req);
        assertThat(submitted.status()).as(submitted.body().toString()).isEqualTo(200);
        long id = submitted.data().path("id").asLong();
        // 提交成功只代表命令已提交，不代表播放成功
        assertThat(submitted.data().path("result").isNull()).isTrue();
        assertThat(submitted.data().path("active").asBoolean()).isTrue();

        JsonNode done = awaitFinished(id);
        assertThat(done.path("result").asString()).as(done.toString()).isEqualTo("COMPLETED");
        assertThat(done.path("playedCount").asInt()).isEqualTo(3);
        assertThat(done.path("stage").asString()).isEqualTo("FINISHED");
        assertThat(done.path("a").path("answeredAt").isNull()).isFalse();
        assertThat(done.path("resultMsg").asString()).contains("播放完成");

        String originate = sim.received().stream().filter(l -> l.contains("originate ")).reduce((a, b) -> b).orElseThrow();
        assertThat(originate).contains("sofia/internal/sip:1000@192.168.1.20:5060;transport=udp")
                .contains("'&loop_playback(+3 /usr/share/freeswitch/sounds/test.wav)'")
                .contains("origination_uuid=" + done.path("a").path("uuid").asString())
                .doesNotContain("user/1000");

        // 重复提交返回已有任务，不会重复呼叫
        long count = originates();
        Resp dup = admin.post("/sip/tests/playback", req);
        assertThat(dup.data().path("id").asLong()).isEqualTo(id);
        assertThat(originates()).isEqualTo(count);

        await(() -> {
            try {
                return admin.get("/audits?opType=SIP_TEST_RESULT").data().path("total").asInt() >= 1;
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(5));
        assertThat(admin.get("/audits?opType=SIP_TEST_PLAYBACK").data().path("total").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(admin.get("/sip/tests?callId=reg-1000&profile=internal").data().path("total").asInt()).isEqualTo(1);
    }

    @Test
    @Order(19)
    void contactUserDifferentFromExtensionIsStillFound() throws Exception {
        // Contact 为 sip:x7k2q9@...，按用户部分过滤查不到，需退回查询整个 Profile 后精确匹配
        java.util.Map<String, Object> target = target(null, "reg-1003");
        Resp submitted = admin.post("/sip/tests/playback", body("target", target, "audio", "/tmp/a.wav", "confirmed", true));
        assertThat(submitted.status()).as(submitted.body().toString()).isEqualTo(200);
        JsonNode done = awaitFinished(submitted.data().path("id").asLong());
        assertThat(done.path("result").asString()).isEqualTo("COMPLETED");
        String originate = sim.received().stream().filter(l -> l.contains("originate ")).reduce((a, b) -> b).orElseThrow();
        assertThat(originate).contains("sofia/internal/sip:x7k2q9@192.168.1.40:5060");
    }

    @Test
    @Order(21)
    void playbackFailuresAreExplained() throws Exception {
        java.util.Map<String, Object> target = target("1001", "reg-1001");
        Resp missing = admin.post("/sip/tests/playback", body("target", target, "audio", "/tmp/missing.wav",
                "confirmed", true));
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.body().path("message").asString()).contains("不存在该文件");

        Resp injection = admin.post("/sip/tests/playback", body("target", target, "audio", "/tmp/a.wav' &park",
                "confirmed", true));
        assertThat(injection.status()).isEqualTo(400);

        sim.behavior("1001", SimulatedFreeSwitch.Behavior.REJECT);
        try {
            long rejected = admin.post("/sip/tests/playback", body("target", target, "audio", "/tmp/a.wav",
                    "confirmed", true)).data().path("id").asLong();
            JsonNode r = awaitFinished(rejected);
            assertThat(r.path("result").asString()).isEqualTo("FAILED");
            assertThat(r.path("resultMsg").asString()).contains("未进入播放").contains("CALL_REJECTED");
            assertThat(r.path("playedCount").isNull()).isTrue();

            sim.behavior("1001", SimulatedFreeSwitch.Behavior.HANGUP_DURING_PLAY);
            long interrupted = admin.post("/sip/tests/playback", body("target", target, "audio", "/tmp/a.wav",
                    "loops", 2, "confirmed", true)).data().path("id").asLong();
            JsonNode i = awaitFinished(interrupted);
            assertThat(i.path("result").asString()).as(i.toString()).isEqualTo("INTERRUPTED");
            assertThat(i.path("resultMsg").asString()).contains("播放中断");
        } finally {
            sim.resetBehaviors();
        }

        Resp gone = admin.post("/sip/tests/playback", body("target", java.util.Map.of("nodeId", nodeId, "profile", "internal",
                "user", "1001@192.168.1.5", "callId", "reg-expired", "contact", "<sip:1001@192.168.1.20:5060>"),
                "audio", "/tmp/a.wav", "confirmed", true));
        assertThat(gone.status()).isEqualTo(409);
        assertThat(gone.body().path("message").asString()).contains("请刷新");
    }

    @Test
    @Order(22)
    void multiContactTargetsOnlyTheChosenPhoneAndCanBeStopped() throws Exception {
        sim.behavior("1002", SimulatedFreeSwitch.Behavior.HOLD);
        try {
            java.util.Map<String, Object> phoneB = target("1002", "reg-1002-b");
            Resp submitted = admin.post("/sip/tests/playback", body("target", phoneB, "audio", "/tmp/a.wav",
                    "confirmed", true));
            assertThat(submitted.status()).as(submitted.body().toString()).isEqualTo(200);
            long id = submitted.data().path("id").asLong();
            await(() -> task(id).path("stage").asString().equals("ESTABLISHED"), Duration.ofSeconds(5));

            String originate = sim.received().stream().filter(l -> l.contains("originate ")).reduce((a, b) -> b).orElseThrow();
            assertThat(originate).contains("sip:1002@192.168.1.31:5062;transport=tcp").doesNotContain("192.168.1.30");

            Resp again = admin.post("/sip/tests/playback", body("target", phoneB, "audio", "/tmp/a.wav", "confirmed", true));
            assertThat(again.status()).isEqualTo(409);

            assertThat(admin.post("/sip/tests/" + id + "/stop", null).status()).isEqualTo(428);
            Resp stop = admin.post("/sip/tests/" + id + "/stop", java.util.Map.of("confirmed", true));
            assertThat(stop.status()).as(stop.body().toString()).isEqualTo(200);
            JsonNode done = awaitFinished(id);
            assertThat(done.path("result").asString()).isEqualTo("CANCELLED");
            assertThat(sim.liveTestLegs()).isEmpty();
            assertThat(admin.post("/sip/tests/" + id + "/stop", java.util.Map.of("confirmed", true)).status()).isEqualTo(409);
        } finally {
            sim.resetBehaviors();
        }
    }

    @Test
    @Order(23)
    void bridgeTestCallsAThenBAndCleansUp() throws Exception {
        java.util.Map<String, Object> a = target("1000", "reg-1000");
        java.util.Map<String, Object> b = target("1001", "reg-1001");
        Resp same = admin.post("/sip/tests/bridge", body("a", a, "b", a, "confirmed", true));
        assertThat(same.status()).isEqualTo(400);

        Resp unconfirmed = admin.post("/sip/tests/bridge", body("a", a, "b", b));
        assertThat(unconfirmed.status()).isEqualTo(428);

        long ok = admin.post("/sip/tests/bridge", body("a", a, "b", b, "confirmed", true)).data().path("id").asLong();
        JsonNode bridged = awaitFinished(ok);
        assertThat(bridged.path("result").asString()).as(bridged.toString()).isEqualTo("COMPLETED");
        assertThat(bridged.path("bridgedAt").isNull()).isFalse();
        assertThat(bridged.path("b").path("answeredAt").isNull()).isFalse();
        // 模拟器中 B 端终端先挂断（recv_bye），A 端随之由 FreeSWITCH 挂断
        assertThat(bridged.path("resultMsg").asString()).contains("桥接成功").contains("B 端先挂断");
        String originate = sim.received().stream().filter(l -> l.contains("originate ")).reduce((x, y) -> y).orElseThrow();
        assertThat(originate).contains("&bridge({origination_uuid=" + bridged.path("b").path("uuid").asString());

        sim.behavior("1001", SimulatedFreeSwitch.Behavior.REJECT);
        try {
            long rejected = admin.post("/sip/tests/bridge", body("a", a, "b", b, "confirmed", true)).data().path("id").asLong();
            JsonNode r = awaitFinished(rejected);
            assertThat(r.path("result").asString()).isEqualTo("FAILED");
            assertThat(r.path("resultMsg").asString()).contains("B 端未接通");
            assertThat(r.path("bridgedAt").isNull()).isTrue();
            assertThat(sim.liveTestLegs()).isEmpty();
        } finally {
            sim.resetBehaviors();
        }
        assertThat(admin.get("/audits?opType=SIP_TEST_BRIDGE").data().path("total").asInt()).isGreaterThanOrEqualTo(2);
    }

    @Test
    @Order(24)
    void concurrencyLimitAndPermissions() throws Exception {
        assertThat(admin.call("PUT", "/settings", java.util.Map.of("sipTest.nodeConcurrency", "1")).status()).isEqualTo(200);
        sim.behavior("1002", SimulatedFreeSwitch.Behavior.HOLD);
        try {
            long holding = admin.post("/sip/tests/playback", body("target", target("1002", "reg-1002-a"),
                    "audio", "/tmp/a.wav", "confirmed", true)).data().path("id").asLong();
            Resp limited = admin.post("/sip/tests/playback", body("target", target("1000", "reg-1000"),
                    "audio", "/tmp/a.wav", "confirmed", true));
            assertThat(limited.status()).isEqualTo(429);
            admin.post("/sip/tests/" + holding + "/stop", java.util.Map.of("confirmed", true));
            assertThat(awaitFinished(holding).path("result").asString()).isEqualTo("CANCELLED");
        } finally {
            sim.resetBehaviors();
            admin.call("PUT", "/settings", java.util.Map.of("sipTest.nodeConcurrency", "2"));
        }

        long readOnly = 0;
        for (JsonNode r : admin.get("/roles").data()) {
            if (r.path("code").asString().equals("READ_ONLY")) {
                readOnly = r.path("id").asLong();
            }
        }
        admin.post("/users", java.util.Map.of("username", "tester-ro", "password", "Tester12345", "roleIds", List.of(readOnly)));
        Client ro = new Client();
        ro.login("tester-ro", "Tester12345");
        ro.post("/auth/password", java.util.Map.of("oldPassword", "Tester12345", "newPassword", "Tester123456"));
        long before = originates();
        // 有注册查看权限不代表可以发起测试
        assertThat(ro.post("/sip/tests/playback", body("target", target("1000", "reg-1000"), "audio", "/tmp/a.wav",
                "confirmed", true)).status()).isEqualTo(403);
        assertThat(ro.get("/sip/tests").status()).isEqualTo(200);
        assertThat(originates()).isEqualTo(before);
    }

    @Test
    @Order(30)
    void deleteNodeClosesConnection() throws Exception {
        assertThat(admin.call("DELETE", "/nodes/" + nodeId, null).status()).isEqualTo(200);
        assertThat(admin.get("/nodes").data().size()).isZero();
        assertThat(admin.get("/audits?opType=NODE_DELETE&nodeId=" + nodeId).data().path("total").asInt()).isEqualTo(1);
        // 历史审计保留（含一次参数非法的失败尝试）
        assertThat(admin.get("/audits?opType=CALL_HANGUP&success=true").data().path("total").asInt()).isEqualTo(1);
        assertThat(admin.get("/audits?opType=CALL_HANGUP&success=false").data().path("total").asInt()).isEqualTo(1);
    }
}
