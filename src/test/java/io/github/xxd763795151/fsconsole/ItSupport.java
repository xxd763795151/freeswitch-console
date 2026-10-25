package io.github.xxd763795151.fsconsole;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 集成测试公共工具：带 Cookie 与 CSRF 的 HTTP 客户端、条件等待、用户与角色创建。
 */
abstract class ItSupport {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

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
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", xsrf());
            String payload = body == null ? "" : json.writeValueAsString(body);
            b.method(method, body == null && (method.equals("GET") || method.equals("DELETE"))
                    ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(payload));
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new Resp(r.statusCode(), r.body().isEmpty() ? null : json.readTree(r.body()));
        }

        Resp get(String path) throws Exception {
            return call("GET", path, null);
        }

        Resp post(String path, Object body) throws Exception {
            return call("POST", path, body == null ? Map.of() : body);
        }

        Resp put(String path, Object body) throws Exception {
            return call("PUT", path, body == null ? Map.of() : body);
        }

        Resp delete(String path) throws Exception {
            return call("DELETE", path, null);
        }

        /** 用 confirmed=true 提交（模拟用户在确认框中确认）。 */
        Resp confirm(String path, Map<String, ?> body) throws Exception {
            Map<String, Object> m = new java.util.LinkedHashMap<>(body);
            m.put("confirmed", true);
            return post(path, m);
        }

        Resp login(String user, String password) throws Exception {
            get("/auth/csrf");
            return post("/auth/login", Map.of("username", user, "password", password));
        }
    }

    record Resp(int status, JsonNode body) {
        JsonNode data() {
            return body.path("data");
        }

        int code() {
            return body == null ? 0 : body.path("code").asInt();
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

    /** 首次登录改密后的客户端。 */
    Client loginChanged(String user, String initial, String changed) throws Exception {
        Client c = new Client();
        assertThat(c.login(user, initial).status()).isEqualTo(200);
        assertThat(c.post("/auth/password", Map.of("oldPassword", initial, "newPassword", changed)).status()).isEqualTo(200);
        return c;
    }

    long roleId(Client admin, String code) throws Exception {
        for (JsonNode r : admin.get("/roles").data()) {
            if (r.path("code").asString().equals(code)) {
                return r.path("id").asLong();
            }
        }
        throw new IllegalStateException("role not found: " + code);
    }

    /** 以指定角色创建用户并完成首次改密。 */
    Client userWithRole(Client admin, String username, long roleId) throws Exception {
        Resp created = admin.post("/users", Map.of("username", username, "password", "Init12345",
                "roleIds", List.of(roleId)));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        return loginChanged(username, "Init12345", "Changed12345");
    }

    /** 以给定权限创建自定义角色（可访问全部节点）。 */
    long customRole(Client admin, String code, List<String> permissions) throws Exception {
        Resp role = admin.post("/roles", Map.of("code", code, "name", code, "allNodes", true, "groupIds", List.of(),
                "permissions", permissions));
        assertThat(role.status()).as(role.body().toString()).isEqualTo(200);
        return role.data().asLong();
    }
}
