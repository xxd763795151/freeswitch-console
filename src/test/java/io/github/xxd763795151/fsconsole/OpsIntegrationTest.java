package io.github.xxd763795151.fsconsole;

import io.github.xxd763795151.fsconsole.sim.SimulatedFreeSwitch;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V1.5 诊断与批量运维端到端测试：真实 Spring Boot（随机端口、临时 H2）+ 模拟 FreeSWITCH。
 * 验证运行态操作的授权与确认、能力探测、模板、批量任务、追踪、诊断、SIP Trace 与告警。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OpsIntegrationTest extends ItSupport {

    /** 可拨动的业务时钟（租约到期、告警持续时间）。 */
    @TestConfiguration
    static class TestClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(java.time.ZoneId.systemDefault());
        }
    }

    static SimulatedFreeSwitch sim;
    static Path dataDir;
    static long nodeId;
    static Client admin;
    static Client ops;
    static Client viewer;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws Exception {
        dataDir = Files.createTempDirectory("fsconsole-ops-it");
        sim = SimulatedFreeSwitch.start("ClueCon");
        registry.add("fsconsole.data-dir", () -> dataDir.toString());
        registry.add("fsconsole.log-dir", () -> dataDir.resolve("logs").toString());
        registry.add("fsconsole.security.init-admin-password", () -> "Admin12345");
    }

    @AfterAll
    static void shutdown() {
        if (sim != null) {
            sim.close();
        }
    }

    JsonNode runtime() throws Exception {
        return admin.get("/nodes/" + nodeId).data().path("runtime");
    }

    List<String> received(String prefix) {
        List<String> list = new ArrayList<>();
        for (String line : sim.received()) {
            if (line.contains(prefix)) {
                list.add(line);
            }
        }
        return list;
    }

    @Test
    @Order(1)
    void setUp() throws Exception {
        admin = loginChanged("admin", "Admin12345", "Admin123456");
        Resp created = admin.post("/nodes", Map.of("name", "sim-ops", "host", "127.0.0.1", "port", sim.port(),
                "password", "ClueCon"));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        nodeId = created.data().asLong();
        await(() -> {
            try {
                JsonNode rt = runtime();
                return "ONLINE".equals(rt.path("connection").path("state").asString())
                        && rt.path("modules").isArray() && rt.path("gatewayTotal").asInt() == 2;
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(15));
        // 前端按 runtime.online 判断节点是否可选，必须出现在接口输出中
        assertThat(runtime().path("online").asBoolean()).isTrue();
        assertThat(admin.get("/nodes").data().get(0).path("runtime").path("online").asBoolean()).isTrue();
        ops = userWithRole(admin, "ops", roleId(admin, "OPS_ADMIN"));
        viewer = userWithRole(admin, "viewer", roleId(admin, "READ_ONLY"));
    }

    @Test
    @Order(2)
    void capabilitiesAreTriState() throws Exception {
        Resp cap = admin.get("/nodes/" + nodeId + "/capabilities");
        assertThat(cap.status()).isEqualTo(200);
        Map<String, String> status = new java.util.HashMap<>();
        cap.data().path("items").forEach(i -> status.put(i.path("key").asString(), i.path("status").asString()));
        assertThat(status.get("SOFIA")).isEqualTo("SUPPORTED");
        assertThat(status.get("MODULE_CONTROL")).isEqualTo("SUPPORTED");
        assertThat(status.get("HTTP_AUDIO")).isEqualTo("UNSUPPORTED");
        assertThat(cap.data().path("apiCount").asInt()).isGreaterThan(10);
        // 手动探测限频
        assertThat(admin.post("/nodes/" + nodeId + "/capabilities/refresh", null).status()).isEqualTo(200);
        assertThat(admin.post("/nodes/" + nodeId + "/capabilities/refresh", null).status()).isEqualTo(429);
        assertThat(viewer.get("/nodes/" + nodeId + "/capabilities").status()).isEqualTo(200);
    }

    @Test
    @Order(3)
    void profileControlRequiresConfirmationAndPermissions() throws Exception {
        String base = "/sip/profiles/" + nodeId + "/internal/";
        Resp unconfirmed = admin.post(base + "rescan", null);
        assertThat(unconfirmed.status()).isEqualTo(428);
        assertThat(unconfirmed.code()).isEqualTo(4280);
        assertThat(unconfirmed.body().path("data").path("operation").asString()).isEqualTo("sofia profile internal rescan");
        assertThat(received("sofia profile internal rescan")).isEmpty();
        Resp ok = admin.confirm(base + "rescan", Map.of());
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
        assertThat(ok.data().path("riskLevel").asString()).isEqualTo("CHANGE");
        assertThat(received("sofia profile internal rescan")).hasSize(1);

        // 只读用户无 profile:control；运维管理员无 command:dangerous，不能重启
        assertThat(viewer.confirm(base + "rescan", Map.of()).status()).isEqualTo(403);
        Resp opsRestart = ops.confirm(base + "restart", Map.of());
        assertThat(opsRestart.status()).isEqualTo(403);
        assertThat(opsRestart.body().path("message").asString()).contains("command:dangerous");
        assertThat(ops.confirm(base + "rescan", Map.of()).status()).isEqualTo(200);
        assertThat(admin.confirm("/sip/profiles/" + nodeId + "/bad%20name/rescan", Map.of()).status()).isEqualTo(400);

        // 停止的 Profile 不再出现在 sofia xmlstatus 中，但仍可从“曾运行”列表中启动
        Resp stop = admin.confirm("/sip/profiles/" + nodeId + "/external/stop", Map.of());
        assertThat(stop.status()).as(stop.body().toString()).isEqualTo(200);
        assertThat(stop.data().path("riskLevel").asString()).isEqualTo("HIGH");
        JsonNode profiles = admin.get("/sip/profiles?nodeId=" + nodeId + "&refresh=true").data().path("rows");
        assertThat(profiles.size()).isEqualTo(1);
        JsonNode known = admin.get("/sip/profiles/" + nodeId + "/known").data();
        assertThat(known.toString()).contains("\"name\":\"external\",\"running\":false");
        assertThat(admin.confirm("/sip/profiles/" + nodeId + "/external/start", Map.of()).status()).isEqualTo(200);
        assertThat(admin.get("/sip/profiles?nodeId=" + nodeId + "&refresh=true").data().path("rows").size()).isEqualTo(2);
    }

    @Test
    @Order(4)
    void gatewayControlChecksOwningProfile() throws Exception {
        // gw1 属于 external：以 internal 的名义操作被拒绝，且不下发命令
        Resp wrong = admin.confirm("/sip/gateways/" + nodeId + "/internal/gw1/kill", Map.of());
        assertThat(wrong.status()).isEqualTo(404);
        assertThat(received("killgw")).isEmpty();
        assertThat(admin.confirm("/sip/gateways/" + nodeId + "/external/_all_/kill", Map.of()).status()).isEqualTo(400);

        assertThat(admin.post("/sip/gateways/" + nodeId + "/external/gw1/register", null).status()).isEqualTo(428);
        assertThat(admin.confirm("/sip/gateways/" + nodeId + "/external/gw1/register", Map.of()).status()).isEqualTo(200);
        assertThat(received("sofia profile external register gw1")).hasSize(1);

        Resp kill = ops.confirm("/sip/gateways/" + nodeId + "/external/gw1/kill", Map.of());
        assertThat(kill.status()).as(kill.body().toString()).isEqualTo(200);
        JsonNode rows = admin.get("/sip/gateways?nodeId=" + nodeId + "&refresh=true").data().path("rows");
        assertThat(rows.size()).isEqualTo(1);
        assertThat(rows.get(0).path("name").asString()).isEqualTo("gw2");
        assertThat(viewer.confirm("/sip/gateways/" + nodeId + "/external/gw2/kill", Map.of()).status()).isEqualTo(403);
        // 重新扫描 Profile 恢复运行态删除的网关
        admin.confirm("/sip/profiles/" + nodeId + "/external/rescan", Map.of());
        assertThat(admin.get("/sip/gateways?nodeId=" + nodeId + "&refresh=true").data().path("rows").size()).isEqualTo(2);
    }

    @Test
    @Order(5)
    void rawConsoleCannotBypassFeaturePermissions() throws Exception {
        long role = customRole(admin, "CONSOLE_ONLY", List.of("node:view", "command:execute"));
        Client consoleOnly = userWithRole(admin, "console-only", role);
        Resp rescan = consoleOnly.post("/console/execute", Map.of("nodeId", nodeId, "command", "sofia profile internal rescan",
                "confirmed", true));
        assertThat(rescan.status()).isEqualTo(403);
        assertThat(rescan.body().path("message").asString()).contains("profile:control");
        // 控制台风险预览与执行一致：受保护模块显示为禁止
        Resp preview = admin.post("/console/classify", Map.of("command", "unload mod_event_socket"));
        assertThat(preview.data().path("level").asString()).isEqualTo("FORBIDDEN");
        Resp opsRaw = ops.post("/console/execute", Map.of("nodeId", nodeId, "command", "sofia profile internal rescan",
                "confirmed", true));
        assertThat(opsRaw.status()).as(opsRaw.body().toString()).isEqualTo(200);
    }

    @Test
    @Order(6)
    void moduleControlProtectsCoreModules() throws Exception {
        String base = "/modules/" + nodeId + "/";
        Resp esl = admin.confirm(base + "mod_event_socket/unload", Map.of());
        assertThat(esl.status()).isEqualTo(403);
        assertThat(esl.body().path("message").asString()).contains("受保护");
        assertThat(admin.confirm(base + "mod_sofia/reload", Map.of()).status()).isEqualTo(403);
        assertThat(received("unload mod_event_socket")).isEmpty();

        JsonNode list = admin.get(base.substring(0, base.length() - 1) + "?refresh=true").data();
        assertThat(list.path("protectedModules").toString()).contains("mod_event_socket", "mod_sofia");

        assertThat(admin.post(base + "mod_xml_curl/unload", null).status()).isEqualTo(428);
        assertThat(ops.confirm(base + "mod_xml_curl/unload", Map.of()).status()).isEqualTo(403);
        Resp unload = admin.confirm(base + "mod_xml_curl/unload", Map.of());
        assertThat(unload.status()).as(unload.body().toString()).isEqualTo(200);
        assertThat(unload.data().path("modules").path("modules").toString()).doesNotContain("mod_xml_curl");
        Resp load = ops.confirm(base + "mod_xml_curl/load", Map.of());
        assertThat(load.status()).as(load.body().toString()).isEqualTo(200);
        assertThat(load.data().path("modules").path("modules").toString()).contains("mod_xml_curl");
        assertThat(admin.confirm(base + "mod_xml_curl/frobnicate", Map.of()).status()).isEqualTo(400);
    }

    @Test
    @Order(7)
    void registrationDiagnosisAndFlush() throws Exception {
        JsonNode multi = admin.get("/sip/registrations/diagnose?user=1002&nodeId=" + nodeId).data();
        assertThat(multi.path("registered").asBoolean()).isTrue();
        assertThat(multi.path("entries").size()).isEqualTo(2);
        JsonNode none = viewer.get("/sip/registrations/diagnose?user=9999").data();
        assertThat(none.path("registered").asBoolean()).isFalse();
        assertThat(none.path("conclusion").asString()).contains("均未查到");

        String path = "/sip/registrations/" + nodeId + "/internal/flush";
        Map<String, Object> body = Map.of("user", "1000@192.168.1.5", "callId", "reg-1000");
        assertThat(admin.post(path, body).status()).isEqualTo(428);
        assertThat(viewer.confirm(path, body).status()).isEqualTo(403);
        Resp flushed = admin.confirm(path, body);
        assertThat(flushed.status()).as(flushed.body().toString()).isEqualTo(200);
        assertThat(received("sofia profile internal flush_inbound_reg reg-1000")).hasSize(1);
        // 含 @ 的 Call-ID 会被 FreeSWITCH 当作 user@host，不能按 Call-ID 清理
        Resp at = admin.confirm(path, Map.of("user", "1000@192.168.1.5", "callId", "abc@host"));
        assertThat(at.status()).isEqualTo(400);
        // 已不存在的注册
        assertThat(admin.confirm(path, Map.of("user", "1000@192.168.1.5", "callId", "gone")).status()).isEqualTo(409);
    }

    @Test
    @Order(8)
    void commandTemplatesCannotWidenPermissions() throws Exception {
        Map<String, Object> kill = Map.of("name", "挂断指定通话", "category", "通话", "template", "uuid_kill ${uuid}",
                "params", List.of(Map.of("name", "uuid", "label", "UUID", "type", "UUID", "required", true)));
        assertThat(viewer.post("/console/templates", kill).status()).isEqualTo(403);
        Resp created = ops.post("/console/templates", kill);
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        long id = created.data().path("id").asLong();
        assertThat(created.data().path("risk").asString()).isEqualTo("CHANGE");
        assertThat(ops.post("/console/templates", kill).status()).isEqualTo(409);

        // 定义校验：首词必须是固定命令、禁止的命令不能保存
        assertThat(ops.post("/console/templates", Map.of("name", "bad1", "template", "${cmd} status",
                "params", List.of(Map.of("name", "cmd", "type", "IDENTIFIER", "required", true)))).status()).isEqualTo(400);
        Resp lua = ops.post("/console/templates", Map.of("name", "bad2", "template", "lua ${f}",
                "params", List.of(Map.of("name", "f", "type", "TEXT", "required", true))));
        assertThat(lua.status()).isEqualTo(400);
        assertThat(lua.body().path("message").asString()).contains("禁止");

        // 执行仍按实际命令授权：只有 command:execute 的角色不能通过模板挂断通话
        long role = customRole(admin, "TEMPLATE_USER", List.of("node:view", "command:execute"));
        Client tplUser = userWithRole(admin, "tpl-user", role);
        String uuid = sim.channelIds().iterator().next();
        Map<String, Object> exec = Map.of("nodeId", nodeId, "params", Map.of("uuid", uuid), "confirmed", true);
        Resp denied = tplUser.post("/console/templates/" + id + "/execute", exec);
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.body().path("message").asString()).contains("call:hangup");
        assertThat(tplUser.post("/console/templates/" + id + "/execute",
                Map.of("nodeId", nodeId, "params", Map.of("uuid", "not-a-uuid"), "confirmed", true)).status()).isEqualTo(400);
        assertThat(tplUser.get("/console/templates").data().size()).isEqualTo(1);
        assertThat(tplUser.get("/console/templates?all=true").status()).isEqualTo(403);

        Resp ok = admin.post("/console/templates/" + id + "/execute", Map.of("nodeId", nodeId, "params", Map.of("uuid", uuid)));
        assertThat(ok.status()).isEqualTo(428);
        ok = admin.post("/console/templates/" + id + "/execute", exec);
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
        assertThat(ok.data().path("command").asString()).isEqualTo("uuid_kill " + uuid);

        Resp preview = tplUser.post("/console/templates/preview", Map.of("template", "sofia profile ${p} killgw ${g}",
                "params", List.of(Map.of("name", "p", "type", "IDENTIFIER", "required", true),
                        Map.of("name", "g", "type", "IDENTIFIER", "required", true)),
                "values", Map.of("p", "external", "g", "_all_")));
        assertThat(preview.data().path("risk").asString()).isEqualTo("HIGH");

        assertThat(ops.post("/console/templates/" + id + "/disable", null).data().path("enabled").asBoolean()).isFalse();
        assertThat(tplUser.get("/console/templates").data().size()).isZero();
        assertThat(admin.post("/console/templates/" + id + "/execute", exec).status()).isEqualTo(400);
        assertThat(ops.delete("/console/templates/" + id).status()).isEqualTo(200);
        // 后台命令历史可按模式筛选
        assertThat(admin.get("/console/history?mode=BGAPI").status()).isEqualTo(200);
    }

    static long node2Id;

    JsonNode awaitTask(Client c, long id) throws Exception {
        await(() -> {
            try {
                String s = c.get("/tasks/" + id).data().path("task").path("status").asString();
                return !s.equals("PENDING") && !s.equals("RUNNING");
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(30));
        return c.get("/tasks/" + id).data();
    }

    static String rid() {
        return "it-" + java.util.UUID.randomUUID();
    }

    @Test
    @Order(9)
    void batchTasksAreIdempotentAndAuthorized() throws Exception {
        Resp created = admin.post("/nodes", Map.of("name", "sim-ops-2", "host", "127.0.0.1", "port", sim.port(),
                "password", "ClueCon"));
        node2Id = created.data().asLong();
        await(() -> {
            try {
                return "ONLINE".equals(admin.get("/nodes/" + node2Id).data().path("runtime").path("connection").path("state").asString());
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(15));

        String requestId = rid();
        Map<String, Object> body = Map.of("op", "STATUS", "nodeIds", List.of(nodeId, node2Id), "requestId", requestId);
        assertThat(viewer.post("/tasks", body).status()).isEqualTo(403);
        Resp task = ops.post("/tasks", body);
        assertThat(task.status()).as(task.body().toString()).isEqualTo(200);
        long id = task.data().path("id").asLong();
        assertThat(ops.post("/tasks", body).data().path("id").asLong()).isEqualTo(id);
        JsonNode detail = awaitTask(ops, id);
        assertThat(detail.path("task").path("status").asString()).isEqualTo("SUCCESS");
        assertThat(detail.path("task").path("successCount").asInt()).isEqualTo(2);
        assertThat(detail.path("items").size()).isEqualTo(2);
        JsonNode item = detail.path("items").get(0);
        assertThat(item.path("resultSummary").asString()).contains("会话");
        JsonNode full = ops.get("/tasks/" + id + "/items/" + item.path("id").asLong()).data();
        assertThat(full.path("resultText").asString()).contains("session(s)");
        // 只读用户可查看任务，但不能取消
        assertThat(viewer.get("/tasks").data().path("total").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(viewer.post("/tasks/" + id + "/cancel", null).status()).isEqualTo(403);
        assertThat(ops.post("/tasks/" + id + "/cancel", null).status()).isEqualTo(409);

        // 状态变更类批量操作：需要 task:change 与二次确认
        Map<String, Object> reload = Map.of("op", "RELOADXML", "nodeIds", List.of(nodeId, node2Id), "requestId", rid());
        Resp unconfirmed = ops.post("/tasks", reload);
        assertThat(unconfirmed.status()).isEqualTo(428);
        assertThat(unconfirmed.body().path("data").path("node").asString()).contains("2 个节点");
        long reloadId = ops.confirm("/tasks", reload).data().path("id").asLong();
        assertThat(awaitTask(ops, reloadId).path("task").path("status").asString()).isEqualTo("SUCCESS");
        long noChange = customRole(admin, "BATCH_READ", List.of("node:view", "task:view", "task:execute", "command:execute"));
        Client batchRead = userWithRole(admin, "batch-read", noChange);
        Resp denied = batchRead.confirm("/tasks", Map.of("op", "COMMAND", "command", "reloadxml",
                "nodeIds", List.of(nodeId), "requestId", rid()));
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.body().path("message").asString()).contains("task:change");
        Resp readCmd = batchRead.post("/tasks", Map.of("op", "COMMAND", "command", "api version",
                "nodeIds", List.of(nodeId), "requestId", rid()));
        assertThat(readCmd.status()).as(readCmd.body().toString()).isEqualTo(200);
        assertThat(awaitTask(batchRead, readCmd.data().path("id").asLong()).path("items").get(0).path("resultSummary").asString())
                .contains("FreeSWITCH Version");

        // 高风险批量命令：运维管理员缺少 command:dangerous；超级管理员执行时强制串行、失败即停
        Map<String, Object> restart = Map.of("op", "COMMAND", "command", "sofia profile internal restart",
                "nodeIds", List.of(nodeId, node2Id), "requestId", rid());
        assertThat(ops.confirm("/tasks", restart).status()).isEqualTo(403);
        Resp high = admin.confirm("/tasks", restart);
        assertThat(high.status()).as(high.body().toString()).isEqualTo(200);
        assertThat(high.data().path("riskLevel").asString()).isEqualTo("HIGH");
        assertThat(high.data().path("maxConcurrency").asInt()).isEqualTo(1);
        assertThat(high.data().path("stopOnFailure").asBoolean()).isTrue();
        awaitTask(admin, high.data().path("id").asLong());
        assertThat(admin.post("/tasks", Map.of("op", "COMMAND", "command", "bgapi status", "nodeIds", List.of(nodeId),
                "requestId", rid())).status()).isEqualTo(400);
        assertThat(admin.post("/tasks", Map.of("op", "COMMAND", "command", "system ls", "nodeIds", List.of(nodeId),
                "requestId", rid())).status()).isEqualTo(403);
    }

    @Test
    @Order(10)
    void cancelOnlyAffectsUndispatchedNodes() throws Exception {
        sim.apiDelay(1500);
        try {
            Resp task = ops.post("/tasks", Map.of("op", "VERSION", "nodeIds", List.of(nodeId, node2Id),
                    "requestId", rid(), "maxConcurrency", 1));
            long id = task.data().path("id").asLong();
            await(() -> {
                try {
                    return ops.get("/tasks/" + id).data().path("items").get(0).path("status").asString().equals("RUNNING");
                } catch (Exception e) {
                    return false;
                }
            }, Duration.ofSeconds(10));
            Resp cancel = ops.post("/tasks/" + id + "/cancel", null);
            assertThat(cancel.status()).as(cancel.body().toString()).isEqualTo(200);
            JsonNode detail = awaitTask(ops, id);
            assertThat(detail.path("task").path("status").asString()).isEqualTo("CANCELLED");
            assertThat(detail.path("items").get(0).path("status").asString()).isEqualTo("SUCCESS");
            assertThat(detail.path("items").get(1).path("status").asString()).isEqualTo("CANCELLED");
            assertThat(detail.path("items").get(1).path("errorMsg").asString()).contains("未下发");
            assertThat(detail.path("task").path("statusNote").asString()).contains("不能撤回");
        } finally {
            sim.apiDelay(0);
        }
    }

    @Test
    @Order(11)
    void healthCheckRunsAsBoundedTask() throws Exception {
        Map<String, Object> body = Map.of("nodeId", nodeId, "requestId", rid());
        assertThat(viewer.post("/diagnose/health", body).status()).isEqualTo(403);
        Resp task = ops.post("/diagnose/health", body);
        assertThat(task.status()).as(task.body().toString()).isEqualTo(200);
        JsonNode detail = awaitTask(ops, task.data().path("id").asLong());
        JsonNode item = detail.path("items").get(0);
        assertThat(item.path("resultType").asString()).isEqualTo("JSON");
        assertThat(item.path("commandCount").asInt()).isBetween(1, 8);
        JsonNode report = json.readTree(ops.get("/tasks/" + task.data().path("id").asLong() + "/items/"
                + item.path("id").asLong()).data().path("resultText").asString());
        List<String> keys = new ArrayList<>();
        report.path("items").forEach(i -> keys.add(i.path("key").asString()));
        assertThat(keys).contains("ESL", "STATUS", "CAPACITY", "SOFIA", "PROFILES", "GATEWAYS", "KEY_MODULES");
        assertThat(report.path("summary").asString()).contains("通过");
    }

    @Autowired
    io.github.xxd763795151.fsconsole.task.OpsTaskMapper taskMapper;
    @Autowired
    io.github.xxd763795151.fsconsole.task.OpsTaskItemMapper itemMapper;
    @Autowired
    io.github.xxd763795151.fsconsole.task.OpsTaskExecutor executor;

    @Test
    @Order(12)
    void interruptedTasksAreNotReplayedAfterRestart() throws Exception {
        var task = new io.github.xxd763795151.fsconsole.task.OpsTaskEntity();
        task.setRequestId(rid());
        task.setOpType("RELOADXML");
        task.setTitle("interrupted");
        task.setRiskLevel("CHANGE");
        task.setStatus("RUNNING");
        task.setCancelRequested(false);
        task.setStopOnFailure(false);
        task.setTotalCount(2);
        task.setSuccessCount(0);
        task.setFailedCount(0);
        task.setCancelledCount(0);
        task.setMaxConcurrency(1);
        task.setTimeoutSec(60);
        task.setUserId(1L);
        task.setUsername("admin");
        task.setCreatedAt(java.time.LocalDateTime.now());
        task.setUpdatedAt(java.time.LocalDateTime.now());
        taskMapper.insert(task);
        for (String status : List.of("RUNNING", "PENDING")) {
            var item = new io.github.xxd763795151.fsconsole.task.OpsTaskItemEntity();
            item.setTaskId(task.getId());
            item.setNodeId(nodeId);
            item.setNodeName("sim-ops");
            item.setSeq(status.equals("RUNNING") ? 0 : 1);
            item.setStatus(status);
            item.setTruncated(false);
            item.setCommandCount(0);
            item.setUpdatedAt(java.time.LocalDateTime.now());
            itemMapper.insert(item);
        }
        int reloads = received("reloadxml").size();
        executor.recover();
        JsonNode detail = admin.get("/tasks/" + task.getId()).data();
        assertThat(detail.path("task").path("status").asString()).isEqualTo("FAILED");
        assertThat(detail.path("task").path("statusNote").asString()).contains("平台重启");
        assertThat(detail.path("items").get(0).path("status").asString()).isEqualTo("UNKNOWN");
        assertThat(detail.path("items").get(1).path("status").asString()).isEqualTo("CANCELLED");
        assertThat(received("reloadxml")).hasSize(reloads);
    }

    static String tracedCallUuid;

    JsonNode traceEvents(Client c, long id) throws Exception {
        return c.get("/traces/channel/" + id + "/events?afterSeq=0&limit=500").data();
    }

    @Test
    @Order(13)
    void channelTraceByNumberCapturesWholeCall() throws Exception {
        assertThat(viewer.get("/traces/channel").status()).isEqualTo(403);
        assertThat(ops.post("/traces/channel", Map.of("nodeId", nodeId)).status()).isEqualTo(400);
        assertThat(ops.post("/traces/channel", Map.of("nodeId", nodeId, "destinationNumber", "+8001")).status()).isEqualTo(400);
        Resp started = ops.post("/traces/channel", Map.of("nodeId", nodeId, "destinationNumber", "8001", "durationMin", 5));
        assertThat(started.status()).as(started.body().toString()).isEqualTo(200);
        long id = started.data().path("id").asLong();
        await(() -> sim.received().contains("filter Caller-Destination-Number 8001"), Duration.ofSeconds(5));

        tracedCallUuid = sim.startCall("1001", "8001", 600);
        sim.startCall("1001", "9999", 300);
        await(() -> {
            try {
                return traceEvents(ops, id).path("events").size() >= 12;
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(10));
        Thread.sleep(500);
        JsonNode page = traceEvents(ops, id);
        JsonNode events = page.path("events");
        assertThat(events.size()).isEqualTo(12);
        List<String> names = new ArrayList<>();
        events.forEach(e -> names.add(e.path("eventName").asString()));
        assertThat(names).contains("CHANNEL_CREATE", "CHANNEL_ANSWER", "CHANNEL_BRIDGE", "CHANNEL_HANGUP_COMPLETE", "CHANNEL_DESTROY");
        assertThat(page.path("session").path("followed").size()).isEqualTo(2);
        assertThat(page.toString()).doesNotContain("secret123").doesNotContain("9999");
        assertThat(page.path("nextSeq").asLong()).isEqualTo(events.get(events.size() - 1).path("seq").asLong());
        // 游标之后没有新事件
        assertThat(ops.get("/traces/channel/" + id + "/events?afterSeq=" + page.path("nextSeq").asLong()).data()
                .path("events").size()).isZero();
        assertThat(admin.get("/traces/channel").data().size()).isGreaterThanOrEqualTo(1);

        Resp stop = ops.post("/traces/channel/" + id + "/stop", null);
        assertThat(stop.data().path("active").asBoolean()).isFalse();
        await(() -> sim.received().contains("filter delete Caller-Destination-Number 8001"), Duration.ofSeconds(5));
        await(() -> sim.received().contains("filter delete Unique-ID " + tracedCallUuid), Duration.ofSeconds(5));
    }

    @Test
    @Order(14)
    void channelTraceByUuidRequiresLiveChannel() throws Exception {
        Resp gone = ops.post("/traces/channel", Map.of("nodeId", nodeId, "uuid", java.util.UUID.randomUUID().toString()));
        assertThat(gone.status()).isEqualTo(404);
        assertThat(gone.body().path("message").asString()).contains("历史事件");
        String live = sim.channelIds().iterator().next();
        Resp ok = ops.post("/traces/channel", Map.of("nodeId", nodeId, "uuid", live, "durationMin", 1));
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
        await(() -> sim.received().contains("filter Channel-Call-UUID " + live), Duration.ofSeconds(5));
        assertThat(ops.post("/traces/channel/" + ok.data().path("id").asLong() + "/extend", Map.of("minutes", 2)).status())
                .isEqualTo(200);
        ops.post("/traces/channel/" + ok.data().path("id").asLong() + "/stop", null);
    }

    @Test
    @Order(15)
    void callDiagnosisUsesCollectedEvents() throws Exception {
        assertThat(viewer.get("/diagnose/call?nodeId=" + nodeId + "&uuid=" + tracedCallUuid).status()).isEqualTo(403);
        Resp ended = ops.get("/diagnose/call?nodeId=" + nodeId + "&uuid=" + tracedCallUuid);
        assertThat(ended.status()).as(ended.body().toString()).isEqualTo(200);
        JsonNode d = ended.data();
        assertThat(d.path("exists").asBoolean()).isFalse();
        // 同一呼叫两条腿的事件都会列出（B 腿的 Channel-Call-UUID 指向 A 腿）
        assertThat(d.path("events").size()).isEqualTo(12);
        int own = 0;
        for (JsonNode e : d.path("events")) {
            own += tracedCallUuid.equals(e.path("uniqueId").asString()) ? 1 : 0;
        }
        assertThat(own).isEqualTo(6);
        assertThat(d.path("hangup").path("Hangup-Cause").asString()).isEqualTo("NORMAL_CLEARING");
        assertThat(d.path("rtpStats").path("rtp_audio_in_packet_loss_count").asString()).isEqualTo("3");
        assertThat(d.path("related").size()).isEqualTo(1);

        String live = sim.channelIds().iterator().next();
        JsonNode liveDiag = ops.get("/diagnose/call?nodeId=" + nodeId + "&uuid=" + live).data();
        assertThat(liveDiag.path("exists").asBoolean()).isTrue();
        assertThat(liveDiag.path("detail").path("readCodec").asString()).isEqualTo("PCMA");
        assertThat(liveDiag.path("findings").toString()).contains("不能查询历史事件");
        assertThat(ops.get("/diagnose/call?nodeId=" + nodeId + "&uuid=bad").status()).isEqualTo(400);
    }

    @Test
    @Order(16)
    void gatewayDiagnosisExplainsNoregAndFailures() throws Exception {
        JsonNode noreg = ops.get("/diagnose/gateway?nodeId=" + nodeId + "&profile=external&name=gw2").data();
        assertThat(noreg.path("exists").asBoolean()).isTrue();
        assertThat(noreg.path("overall").asString()).isEqualTo("OK");
        assertThat(noreg.path("findings").toString()).contains("NOREG");

        sim.gatewayState("gw1", "FAIL_WAIT", "DOWN", "403", "Forbidden");
        await(() -> {
            try {
                return ops.get("/diagnose/gateway?nodeId=" + nodeId + "&profile=external&name=gw1").data()
                        .path("recentEvents").size() > 0;
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(5));
        JsonNode gw1 = ops.get("/diagnose/gateway?nodeId=" + nodeId + "&profile=external&name=gw1").data();
        assertThat(gw1.path("recentEvents").get(0).path("status").asString()).isEqualTo("403");
        assertThat(gw1.path("findings").toString()).contains("403 Forbidden");
        // 运行态缓存中的网关状态使用 Ping-Status，而不是 SIP 响应码
        await(() -> {
            try {
                for (JsonNode g : admin.get("/sip/gateways?nodeId=" + nodeId).data().path("rows")) {
                    if (g.path("name").asString().equals("gw1")) {
                        return "DOWN".equals(g.path("status").asString()) || "UP".equals(g.path("status").asString());
                    }
                }
                return false;
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(5));

        JsonNode wrong = ops.get("/diagnose/gateway?nodeId=" + nodeId + "&profile=internal&name=gw1").data();
        assertThat(wrong.path("exists").asBoolean()).isFalse();
        assertThat(viewer.get("/diagnose/gateway?nodeId=" + nodeId + "&name=gw1").status()).isEqualTo(403);
    }

    // ------------------------------------------------------------------ SIP Trace

    @Autowired
    MutableClock clock;
    @Autowired
    io.github.xxd763795151.fsconsole.trace.SipTraceService sipTrace;
    @Autowired
    io.github.xxd763795151.fsconsole.trace.SipTraceSessionMapper sipTraceMapper;

    JsonNode sipMessages(Client c, long id, String query) throws Exception {
        return c.get("/sip-trace/sessions/" + id + "/messages?afterSeq=0&limit=500" + query).data();
    }

    JsonNode sipSession(long id) throws Exception {
        return admin.get("/sip-trace/sessions/" + id).data();
    }

    @Test
    @Order(17)
    void managedSipTraceSessionsShareOneTraceAndCaptureMessages() throws Exception {
        assertThat(viewer.get("/sip-trace/sessions").status()).isEqualTo(403);
        JsonNode status = ops.get("/sip-trace/nodes/" + nodeId + "/status").data();
        assertThat(status.path("coreLogLevel").isNull()).isTrue();
        assertThat(status.path("coreLogLevelNum").isNull()).isTrue();
        assertThat(status.path("coreLevelOk").isNull()).isTrue();
        assertThat(status.path("notes").toString()).contains("核心日志级别未知");
        assertThat(received("fsctl loglevel")).isEmpty();
        assertThat(sim.coreLogLevel()).isEqualTo(7);
        assertThat(status.path("profiles").toString()).contains("internal").contains("external");

        String requestId = rid();
        Map<String, Object> body = Map.of("nodeId", nodeId, "profile", "internal", "mode", "MANAGED", "requestId", requestId);
        Resp needConfirm = ops.post("/sip-trace/sessions", body);
        assertThat(needConfirm.status()).isEqualTo(428);
        assertThat(needConfirm.code()).isEqualTo(4280);
        assertThat(received("siptrace on")).isEmpty();
        Resp first = ops.confirm("/sip-trace/sessions", body);
        assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
        long id1 = first.data().path("id").asLong();
        assertThat(first.data().path("turnedOn").asBoolean()).isTrue();
        assertThat(sim.siptraceProfiles()).contains("internal");
        assertThat(received("sofia profile internal siptrace on")).hasSize(1);
        // 幂等：同一 requestId 返回同一会话，不重复下发
        assertThat(ops.confirm("/sip-trace/sessions", body).data().path("id").asLong()).isEqualTo(id1);
        assertThat(received("sofia profile internal siptrace on")).hasSize(1);

        // 第二个托管会话加入已开启的跟踪：不需要确认，不重复下发
        Resp second = admin.post("/sip-trace/sessions", Map.of("nodeId", nodeId, "profile", "internal", "mode", "MANAGED",
                "requestId", rid()));
        assertThat(second.status()).as(second.body().toString()).isEqualTo(200);
        long id2 = second.data().path("id").asLong();
        assertThat(second.data().path("turnedOn").asBoolean()).isFalse();
        assertThat(received("sofia profile internal siptrace on")).hasSize(1);
        // 托管与仅捕获互斥
        assertThat(ops.post("/sip-trace/sessions", Map.of("nodeId", nodeId, "profile", "internal", "mode", "CAPTURE_ONLY",
                "requestId", rid())).status()).isEqualTo(409);

        await(() -> {
            try {
                return sipMessages(ops, id1, "").path("messages").size() >= 4;
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(10));
        JsonNode page = sipMessages(ops, id1, "");
        // 模拟器交替输出 DEBUG 分片和 CONSOLE 整块，两种格式都应收齐并解析；
        // 插在报文中间的会话日志（Remote SDP）不能混进报文。
        for (JsonNode message : page.path("messages")) {
            assertThat(message.path("method").asString()).isEqualTo("REGISTER");
            assertThat(message.path("callId").asString()).matches("sim-trace-\\d+@[0-9.]+");
            assertThat(message.path("text").asString()).doesNotContain("Remote SDP").doesNotContain("m=audio");
            assertThat(message.path("incomplete").asBoolean()).isFalse();
        }
        JsonNode m0 = page.path("messages").get(0);
        assertThat(m0.path("method").asString()).isEqualTo("REGISTER");
        assertThat(m0.path("request").asBoolean()).isTrue();
        assertThat(m0.path("profile").asString()).isEqualTo("internal");
        assertThat(m0.path("profileSource").asString()).isEqualTo("ENDPOINT");
        assertThat(m0.path("incomplete").asBoolean()).isFalse();
        assertThat(m0.path("callId").asString()).startsWith("sim-trace-");
        assertThat(page.toString()).doesNotContain("0123456789abcdef");
        JsonNode m1 = page.path("messages").get(1);
        assertThat(m1.path("statusCode").asInt()).isEqualTo(200);
        assertThat(m1.path("send").asBoolean()).isTrue();
        assertThat(m1.path("callId").asString()).isEqualTo(m0.path("callId").asString());

        String callId = m0.path("callId").asString();
        JsonNode byCall = sipMessages(ops, id1, "&callId=" + callId).path("messages");
        assertThat(byCall.size()).isEqualTo(2);
        assertThat(sipMessages(ops, id1, "&keyword=no-such-text").path("messages").size()).isZero();
        JsonNode calls = ops.get("/sip-trace/sessions/" + id1 + "/calls").data();
        assertThat(calls.size()).isGreaterThanOrEqualTo(2);
        assertThat(calls.get(0).path("method").asString()).isEqualTo("REGISTER");
        assertThat(calls.get(0).path("lastStatus").asInt()).isEqualTo(200);

        // 先结束的会话不关闭跟踪；最后一个结束时关闭
        Resp stop1 = ops.post("/sip-trace/sessions/" + id1 + "/stop", null);
        assertThat(stop1.data().path("offStatus").asString()).isEqualTo("NOT_OWNER");
        assertThat(sim.siptraceProfiles()).contains("internal");
        assertThat(ops.post("/sip-trace/sessions/" + id1 + "/stop", null).status()).isEqualTo(409);
        Resp stop2 = admin.post("/sip-trace/sessions/" + id2 + "/stop", null);
        assertThat(stop2.data().path("offStatus").asString()).isEqualTo("DONE");
        assertThat(sim.siptraceProfiles()).doesNotContain("internal");
        assertThat(received("sofia profile internal siptrace off")).hasSize(1);
        // 结束后消息仍可在保留期内查看，且不再增长
        long count = sipMessages(ops, id1, "").path("messages").size();
        Thread.sleep(700);
        assertThat(sipMessages(ops, id1, "").path("messages").size()).isEqualTo(count);
        assertThat(sipSession(id1).path("live").asBoolean()).isTrue();
        assertThat(received("fsctl loglevel")).isEmpty();
        assertThat(sim.coreLogLevel()).isEqualTo(7);
    }

    @Test
    @Order(18)
    void captureOnlySessionsNeverToggleSiptrace() throws Exception {
        sim.siptrace("external", true);
        try {
            Resp started = ops.post("/sip-trace/sessions", Map.of("nodeId", nodeId, "profile", "external",
                    "mode", "CAPTURE_ONLY", "requestId", rid()));
            assertThat(started.status()).as(started.body().toString()).isEqualTo(200);
            long id = started.data().path("id").asLong();
            assertThat(started.data().path("notes").toString()).contains("仅捕获");
            assertThat(ops.post("/sip-trace/sessions", Map.of("nodeId", nodeId, "profile", "external", "mode", "MANAGED",
                    "requestId", rid())).status()).isEqualTo(409);
            await(() -> {
                try {
                    return sipMessages(ops, id, "").path("messages").size() >= 2;
                } catch (Exception e) {
                    return false;
                }
            }, Duration.ofSeconds(10));
            JsonNode m = sipMessages(ops, id, "").path("messages").get(0);
            // 紧凑头（i: / v:）与端口 5080 推断到 external
            assertThat(m.path("method").asString()).isEqualTo("OPTIONS");
            assertThat(m.path("profile").asString()).isEqualTo("external");
            assertThat(m.path("callId").asString()).startsWith("sim-trace-");
            Resp stop = ops.post("/sip-trace/sessions/" + id + "/stop", null);
            assertThat(stop.data().path("offStatus").asString()).isEqualTo("NOT_OWNER");
            assertThat(sim.siptraceProfiles()).contains("external");
            assertThat(received("sofia profile external siptrace")).isEmpty();
        } finally {
            sim.siptrace("external", false);
        }
    }

    @Test
    @Order(19)
    void expiredLeaseTurnsPlatformTraceOff() throws Exception {
        Resp started = ops.confirm("/sip-trace/sessions", Map.of("nodeId", nodeId, "profile", "internal", "mode", "MANAGED",
                "requestId", rid(), "leaseMin", 2));
        assertThat(started.status()).as(started.body().toString()).isEqualTo(200);
        long id = started.data().path("id").asLong();
        String lease = started.data().path("leaseUntil").asString();
        Resp renewed = ops.post("/sip-trace/sessions/" + id + "/renew", Map.of("minutes", 5));
        assertThat(renewed.data().path("leaseUntil").asString()).isGreaterThan(lease);
        assertThat(viewer.post("/sip-trace/sessions/" + id + "/renew", null).status()).isEqualTo(403);

        clock.advance(Duration.ofMinutes(6));
        sipTrace.tick();
        await(() -> {
            try {
                return "ENDED".equals(sipSession(id).path("status").asString());
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(10));
        JsonNode s = sipSession(id);
        assertThat(s.path("endReason").asString()).contains("租约");
        assertThat(s.path("offStatus").asString()).isEqualTo("DONE");
        assertThat(sim.siptraceProfiles()).doesNotContain("internal");
        assertThat(ops.post("/sip-trace/sessions/" + id + "/renew", null).status()).isEqualTo(409);
    }

    @Test
    @Order(20)
    void leftoverTracesAreTurnedOffAfterRestartAndReconnect() throws Exception {
        // 平台异常退出时遗留的托管会话：平台开启了 external 的跟踪
        sim.siptrace("external", true);
        var leftover = new io.github.xxd763795151.fsconsole.trace.SipTraceSessionEntity();
        java.time.LocalDateTime now = java.time.LocalDateTime.now(clock);
        leftover.setRequestId(rid());
        leftover.setNodeId(nodeId);
        leftover.setNodeName("sim-ops");
        leftover.setProfile("external");
        leftover.setMode("MANAGED");
        leftover.setStatus("ACTIVE");
        leftover.setTurnedOn(true);
        leftover.setOffAttempts(0);
        leftover.setUserId(1L);
        leftover.setUsername("admin");
        leftover.setStartedAt(now.minusMinutes(1));
        leftover.setLeaseUntil(now.plusMinutes(4));
        leftover.setMaxUntil(now.plusMinutes(59));
        leftover.setCapturedCount(0);
        leftover.setDroppedCount(0);
        leftover.setUpdatedAt(now);
        sipTraceMapper.insert(leftover);
        sipTrace.recover();
        JsonNode recovered = sipSession(leftover.getId());
        assertThat(recovered.path("status").asString()).isEqualTo("ENDED");
        assertThat(recovered.path("offStatus").asString()).isEqualTo("PENDING");
        assertThat(ops.get("/sip-trace/nodes/" + nodeId + "/status").data().path("profiles").toString())
                .contains("\"offPending\":true");

        // 进行中的托管会话：重连后补发 on
        Resp active = ops.confirm("/sip-trace/sessions", Map.of("nodeId", nodeId, "profile", "internal", "mode", "MANAGED",
                "requestId", rid()));
        assertThat(active.status()).as(active.body().toString()).isEqualTo(200);
        long activeId = active.data().path("id").asLong();
        int onBefore = received("sofia profile internal siptrace on").size();
        sim.siptrace("internal", false);   // 模拟 FreeSWITCH 重启丢失跟踪状态
        sim.dropAllConnections();
        await(() -> received("sofia profile external siptrace off").size() == 1
                && received("sofia profile internal siptrace on").size() > onBefore, Duration.ofSeconds(20));
        await(() -> {
            try {
                return "DONE".equals(sipSession(leftover.getId()).path("offStatus").asString());
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(10));
        assertThat(sim.siptraceProfiles()).contains("internal").doesNotContain("external");
        assertThat(sipSession(activeId).path("notes").toString()).contains("重新下发 siptrace on");

        // 关闭失败的记录可人工补发（需确认）
        ops.post("/sip-trace/sessions/" + activeId + "/stop", null);
        var failed = sipTraceMapper.selectById(leftover.getId());
        failed.setOffStatus("FAILED");
        sipTraceMapper.updateById(failed);
        sim.siptrace("external", true);
        Resp retry = ops.post("/sip-trace/sessions/" + leftover.getId() + "/retry-off", null);
        assertThat(retry.status()).isEqualTo(428);
        Resp retried = ops.confirm("/sip-trace/sessions/" + leftover.getId() + "/retry-off", Map.of());
        assertThat(retried.status()).as(retried.body().toString()).isEqualTo(200);
        assertThat(retried.data().path("offStatus").asString()).isEqualTo("DONE");
        assertThat(sim.siptraceProfiles()).doesNotContain("external");
        assertThat(ops.confirm("/sip-trace/sessions/" + leftover.getId() + "/retry-off", Map.of()).status()).isEqualTo(409);
    }

    // ------------------------------------------------------------------ 告警

    @Autowired
    io.github.xxd763795151.fsconsole.alarm.AlarmEngine alarmEngine;

    static long channelRuleId;
    static long channelAlarmId;

    JsonNode activeAlarm(long ruleId, long node) throws Exception {
        for (JsonNode a : admin.get("/alarms/active").data()) {
            if (a.path("ruleId").asLong() == ruleId && a.path("nodeId").asLong() == node) {
                return a;
            }
        }
        return null;
    }

    JsonNode alarmRecord(long id) throws Exception {
        for (JsonNode r : admin.get("/alarms/records?size=200").data().path("records")) {
            if (r.path("id").asLong() == id) {
                return r;
            }
        }
        return null;
    }

    Map<String, Object> channelRule(double threshold, double recovery, boolean enabled) {
        Map<String, Object> rule = new java.util.LinkedHashMap<>();
        rule.put("name", "IT Channel 数");
        rule.put("alarmType", "CHANNEL_THRESHOLD");
        rule.put("severity", "WARNING");
        rule.put("enabled", enabled);
        rule.put("scopeType", "NODE");
        rule.put("scopeId", nodeId);
        rule.put("thresholdMode", "ABSOLUTE");
        rule.put("thresholdValue", threshold);
        rule.put("recoveryValue", recovery);
        rule.put("durationSec", 30);
        rule.put("recoverySec", 0);
        rule.put("cooldownMin", 10);
        return rule;
    }

    @Test
    @Order(21)
    void alarmRulesRequireManagePermission() throws Exception {
        JsonNode rules = viewer.get("/alarms/rules").data();
        assertThat(rules.size()).isEqualTo(9);
        assertThat(rules.toString()).contains("NODE_OFFLINE").contains("\"builtin\":true");
        assertThat(viewer.get("/alarms/rule-types").data().size()).isEqualTo(9);
        assertThat(viewer.post("/alarms/rules", channelRule(1, 1, true)).status()).isEqualTo(403);
        // 恢复值不能高于阈值
        assertThat(ops.post("/alarms/rules", channelRule(1, 5, true)).status()).isEqualTo(400);
        Map<String, Object> wrongMode = channelRule(1, 1, true);
        wrongMode.put("thresholdMode", "AUTO");
        assertThat(ops.post("/alarms/rules", wrongMode).status()).isEqualTo(400);
        Resp created = ops.post("/alarms/rules", channelRule(1, 1, true));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        channelRuleId = created.data().path("id").asLong();
        assertThat(created.data().path("scopeLabel").asString()).contains("sim-ops");
        assertThat(ops.post("/alarms/rules", channelRule(1, 1, true)).status()).isEqualTo(409);
        long builtinId = rules.get(0).path("id").asLong();
        assertThat(ops.delete("/alarms/rules/" + builtinId).status()).isEqualTo(400);
    }

    @Test
    @Order(22)
    void alarmFiresAfterDurationResolvesAndReopensWithinCooldown() throws Exception {
        // 前一个测试刚触发过重连：等待运行态重新采集（数据缺失时告警不改变状态）
        await(() -> {
            try {
                return runtime().path("channels").isNumber();
            } catch (Exception e) {
                return false;
            }
        }, Duration.ofSeconds(30));
        alarmEngine.evaluateNow();
        assertThat(activeAlarm(channelRuleId, nodeId)).as("持续时间未满不触发").isNull();
        clock.advance(Duration.ofSeconds(31));
        alarmEngine.evaluateNow();
        assertThat(alarmEngine.status().lastError()).isNull();
        JsonNode firing = activeAlarm(channelRuleId, nodeId);
        assertThat(firing).as("runtime: %s", runtime()).isNotNull();
        channelAlarmId = firing.path("id").asLong();
        assertThat(firing.path("typeLabel").asString()).isEqualTo("Channel 数超阈值");
        assertThat(firing.path("objectKey").asString()).isEqualTo("-");
        assertThat(firing.path("triggerValue").asString()).endsWith("个");
        assertThat(firing.path("acked").asBoolean()).isFalse();
        JsonNode summary = viewer.get("/alarms/summary").data();
        assertThat(summary.path("firing").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(summary.path("engine").path("lastEvalAt").isNull()).isFalse();

        assertThat(viewer.post("/alarms/records/" + channelAlarmId + "/ack", Map.of("comment", "x")).status()).isEqualTo(403);
        Resp acked = ops.post("/alarms/records/" + channelAlarmId + "/ack", Map.of("comment", "扩容中"));
        assertThat(acked.status()).as(acked.body().toString()).isEqualTo(200);
        assertThat(acked.data().path("acked").asBoolean()).isTrue();
        assertThat(acked.data().path("ackedBy").asString()).isEqualTo("ops");
        alarmEngine.evaluateNow();
        assertThat(activeAlarm(channelRuleId, nodeId).path("acked").asBoolean()).as("引擎更新不覆盖确认").isTrue();

        // 条件恢复
        assertThat(ops.put("/alarms/rules/" + channelRuleId, channelRule(1000, 1000, true)).status()).isEqualTo(200);
        alarmEngine.evaluateNow();
        assertThat(activeAlarm(channelRuleId, nodeId)).isNull();
        JsonNode resolved = alarmRecord(channelAlarmId);
        assertThat(resolved.path("status").asString()).isEqualTo("RESOLVED");
        assertThat(resolved.path("resolveReason").asString()).contains("恢复");
        assertThat(resolved.path("durationSec").asLong()).isGreaterThanOrEqualTo(0);

        // 冷却期内再次触发：重新打开原记录
        assertThat(ops.put("/alarms/rules/" + channelRuleId, channelRule(1, 1, true)).status()).isEqualTo(200);
        alarmEngine.evaluateNow();
        clock.advance(Duration.ofSeconds(31));
        alarmEngine.evaluateNow();
        JsonNode reopened = activeAlarm(channelRuleId, nodeId);
        assertThat(reopened.path("id").asLong()).isEqualTo(channelAlarmId);
        assertThat(reopened.path("occurrence").asInt()).isEqualTo(2);
        assertThat(reopened.path("acked").asBoolean()).isFalse();

        // 停用规则：活动告警恢复
        assertThat(ops.post("/alarms/rules/" + channelRuleId + "/disable", null).status()).isEqualTo(200);
        alarmEngine.evaluateNow();
        assertThat(alarmRecord(channelAlarmId).path("resolveReason").asString()).contains("规则已停用");
        assertThat(admin.get("/alarms/records?status=RESOLVED&ruleId=" + channelRuleId).data().path("total").asLong()).isEqualTo(1);
    }

    @Test
    @Order(23)
    void maintenanceWindowSuppressesNewAlarms() throws Exception {
        int closedPort;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            closedPort = s.getLocalPort();
        }
        Resp created = admin.post("/nodes", Map.of("name", "sim-offline", "host", "127.0.0.1", "port", closedPort,
                "password", "ClueCon"));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        long offline = created.data().asLong();
        long offlineRule = 0;
        for (JsonNode r : admin.get("/alarms/rules").data()) {
            if ("NODE_OFFLINE".equals(r.path("alarmType").asString())) {
                offlineRule = r.path("id").asLong();
            }
        }
        String ends = java.time.LocalDateTime.now(clock).plusHours(1).withNano(0).toString();
        assertThat(viewer.post("/alarms/maintenance", Map.of("nodeId", offline, "reason", "x", "endsAt", ends)).status())
                .isEqualTo(403);
        assertThat(ops.post("/alarms/maintenance", Map.of("nodeId", offline, "reason", "", "endsAt", ends)).status())
                .isEqualTo(400);
        Resp window = ops.post("/alarms/maintenance", Map.of("nodeId", offline, "reason", "升级维护", "endsAt", ends));
        assertThat(window.status()).as(window.body().toString()).isEqualTo(200);
        assertThat(window.data().path("active").asBoolean()).isTrue();
        assertThat(viewer.get("/alarms/summary").data().path("maintenanceNodes").asInt()).isGreaterThanOrEqualTo(1);

        alarmEngine.evaluateNow();
        clock.advance(Duration.ofSeconds(61));
        alarmEngine.evaluateNow();
        assertThat(activeAlarm(offlineRule, offline)).as("维护期间不产生新告警").isNull();

        Resp ended = ops.post("/alarms/maintenance/" + window.data().path("id").asLong() + "/end", null);
        assertThat(ended.data().path("active").asBoolean()).isFalse();
        assertThat(ops.post("/alarms/maintenance/" + window.data().path("id").asLong() + "/end", null).status()).isEqualTo(409);
        alarmEngine.evaluateNow();
        clock.advance(Duration.ofSeconds(61));
        alarmEngine.evaluateNow();
        JsonNode alarm = activeAlarm(offlineRule, offline);
        assertThat(alarm).isNotNull();
        assertThat(alarm.path("severity").asString()).isEqualTo("CRITICAL");
        assertThat(alarm.path("message").asString()).contains("sim-offline");
        assertThat(admin.get("/alarms/active?nodeId=" + offline).data().size()).isGreaterThanOrEqualTo(1);

        // 节点删除：活动告警恢复，历史保留
        assertThat(admin.delete("/nodes/" + offline).status()).isEqualTo(200);
        alarmEngine.evaluateNow();
        assertThat(alarmRecord(alarm.path("id").asLong()).path("resolveReason").asString()).contains("节点已删除");
    }

    // ------------------------------------------------------------------ 数据保留

    @Autowired
    io.github.xxd763795151.fsconsole.alarm.AlarmRecordMapper alarmRecordMapper;
    @Autowired
    io.github.xxd763795151.fsconsole.alarm.AlarmMaintenanceMapper maintenanceMapper;

    io.github.xxd763795151.fsconsole.task.OpsTaskEntity oldTask(String status, java.time.LocalDateTime finishedAt) {
        java.time.LocalDateTime old = java.time.LocalDateTime.now().minusDays(100);
        var task = new io.github.xxd763795151.fsconsole.task.OpsTaskEntity();
        task.setRequestId(rid());
        task.setOpType("STATUS");
        task.setTitle("retention");
        task.setRiskLevel("READ");
        task.setStatus(status);
        task.setCancelRequested(false);
        task.setStopOnFailure(false);
        task.setTotalCount(1);
        task.setSuccessCount(0);
        task.setFailedCount(0);
        task.setCancelledCount(0);
        task.setMaxConcurrency(1);
        task.setTimeoutSec(60);
        task.setUserId(1L);
        task.setUsername("admin");
        task.setCreatedAt(old);
        task.setFinishedAt(finishedAt);
        task.setUpdatedAt(old);
        taskMapper.insert(task);
        var item = new io.github.xxd763795151.fsconsole.task.OpsTaskItemEntity();
        item.setTaskId(task.getId());
        item.setNodeId(nodeId);
        item.setNodeName("sim-ops");
        item.setSeq(0);
        item.setStatus("SUCCESS");
        item.setTruncated(false);
        item.setCommandCount(1);
        item.setUpdatedAt(old);
        itemMapper.insert(item);
        return task;
    }

    io.github.xxd763795151.fsconsole.alarm.AlarmRecordEntity oldAlarm(String status, String activeKey) {
        java.time.LocalDateTime old = java.time.LocalDateTime.now().minusDays(100);
        var r = new io.github.xxd763795151.fsconsole.alarm.AlarmRecordEntity();
        r.setActiveKey(activeKey);
        r.setRuleId(999_999L);
        r.setRuleName("retention");
        r.setAlarmType("NODE_OFFLINE");
        r.setSeverity("INFO");
        r.setNodeId(nodeId);
        r.setNodeName("sim-ops");
        r.setObjectKey("-");
        r.setStatus(status);
        r.setOccurrence(1);
        r.setFiredAt(old);
        r.setLastSeenAt(old);
        r.setResolvedAt("RESOLVED".equals(status) ? old : null);
        r.setAcked(false);
        alarmRecordMapper.insert(r);
        return r;
    }

    io.github.xxd763795151.fsconsole.trace.SipTraceSessionEntity oldTrace(String offStatus) {
        java.time.LocalDateTime old = java.time.LocalDateTime.now().minusDays(100);
        var e = new io.github.xxd763795151.fsconsole.trace.SipTraceSessionEntity();
        e.setRequestId(rid());
        e.setNodeId(nodeId);
        e.setNodeName("sim-ops");
        e.setProfile("retention");
        e.setMode("MANAGED");
        e.setStatus("ENDED");
        e.setTurnedOn(true);
        e.setOffStatus(offStatus);
        e.setOffAttempts(0);
        e.setStartedAt(old);
        e.setLeaseUntil(old);
        e.setMaxUntil(old);
        e.setEndedAt(old);
        e.setCapturedCount(0);
        e.setDroppedCount(0);
        e.setUpdatedAt(old);
        sipTraceMapper.insert(e);
        return e;
    }

    @Test
    @Order(24)
    void retentionKeepsUnfinishedAndUnsettledRecords() throws Exception {
        java.time.LocalDateTime old = java.time.LocalDateTime.now().minusDays(100);
        var finished = oldTask("SUCCESS", old);
        var running = oldTask("RUNNING", null);
        var resolved = oldAlarm("RESOLVED", null);
        var firing = oldAlarm("FIRING", "it-retention-firing");
        var window = new io.github.xxd763795151.fsconsole.alarm.AlarmMaintenanceEntity();
        window.setNodeId(nodeId);
        window.setNodeName("sim-ops");
        window.setReason("retention");
        window.setStartsAt(old);
        window.setEndsAt(old.plusHours(1));
        window.setCreatedAt(old);
        maintenanceMapper.insert(window);
        var traceDone = oldTrace("DONE");
        var traceFailed = oldTrace("FAILED");

        assertThat(viewer.post("/retention/run", null).status()).isEqualTo(403);
        Resp run = admin.post("/retention/run", null);
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        assertThat(run.data().path("deleted").toString()).contains("运维任务").contains("已恢复告警").contains("SIP Trace 会话");

        assertThat(taskMapper.selectById(finished.getId())).isNull();
        assertThat(itemMapper.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<io.github.xxd763795151.fsconsole.task.OpsTaskItemEntity>lambdaQuery()
                .eq(io.github.xxd763795151.fsconsole.task.OpsTaskItemEntity::getTaskId, finished.getId()))).isZero();
        assertThat(taskMapper.selectById(running.getId())).as("未结束的任务不清理").isNotNull();
        assertThat(alarmRecordMapper.selectById(resolved.getId())).isNull();
        assertThat(alarmRecordMapper.selectById(firing.getId())).as("告警中的记录不清理").isNotNull();
        assertThat(maintenanceMapper.selectById(window.getId())).isNull();
        assertThat(sipTraceMapper.selectById(traceDone.getId())).isNull();
        assertThat(sipTraceMapper.selectById(traceFailed.getId())).as("关闭失败的 SIP Trace 不清理").isNotNull();

        // 清理测试数据，避免影响告警视图
        alarmRecordMapper.deleteById(firing.getId());
        sipTraceMapper.deleteById(traceFailed.getId());
    }
}
