package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.command.ApiResponse;
import io.github.xxd763795151.esl.exception.AuthenticationException;
import io.github.xxd763795151.esl.exception.CommandTimeoutException;
import io.github.xxd763795151.esl.exception.RudeRejectionException;
import io.github.xxd763795151.esl.inbound.InboundClient;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;
import io.github.xxd763795151.fsconsole.esl.parser.StatusParser;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 节点连接测试：TCP → ESL 认证 → API 执行 → 版本 → 状态，逐步返回结果与失败原因。只执行只读命令。
 */
@Component
public class ConnectionTester {

    private final EslClientFactory factory;

    public ConnectionTester(EslClientFactory factory) {
        this.factory = factory;
    }

    public TestResult test(String host, int port, String password, Duration connectTimeout, Duration commandTimeout) {
        List<Step> steps = new ArrayList<>();
        String version = null;
        StatusInfo status = null;

        long t0 = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), (int) connectTimeout.toMillis());
            steps.add(Step.ok("TCP 连接", t0, "已连接 " + host + ":" + port));
        } catch (UnknownHostException e) {
            steps.add(Step.fail("TCP 连接", t0, "无法解析主机名 " + host));
            return new TestResult(false, steps, null, null);
        } catch (SocketTimeoutException e) {
            steps.add(Step.fail("TCP 连接", t0, "连接超时（" + connectTimeout.toMillis() + "ms），请检查网络与防火墙"));
            return new TestResult(false, steps, null, null);
        } catch (Exception e) {
            steps.add(Step.fail("TCP 连接", t0, "连接失败: " + e.getMessage() + "，请检查 ESL 是否监听该地址与端口"));
            return new TestResult(false, steps, null, null);
        }

        NodeEndpoint endpoint = new NodeEndpoint(0, "test", host, port, password, connectTimeout, commandTimeout);
        InboundClient client = factory.probeClient(endpoint);
        try {
            long t1 = System.nanoTime();
            try {
                client.connect().get(connectTimeout.toMillis() + 2000, TimeUnit.MILLISECONDS);
                steps.add(Step.ok("ESL 认证", t1, "认证成功"));
            } catch (Exception e) {
                Throwable cause = NodeSession.unwrap(e.getCause() != null ? e.getCause() : e);
                String msg;
                if (cause instanceof AuthenticationException) {
                    msg = "认证失败：ESL 密码错误";
                } else if (cause instanceof RudeRejectionException) {
                    msg = "连接被拒绝：来源 IP 不在 event_socket 的 ACL 允许范围内";
                } else if (cause instanceof CommandTimeoutException || cause instanceof java.util.concurrent.TimeoutException) {
                    msg = "等待 ESL 认证请求超时：端口可能不是 FreeSWITCH Event Socket";
                } else {
                    msg = NodeSession.describe(cause);
                }
                steps.add(Step.fail("ESL 认证", t1, msg));
                return new TestResult(false, steps, null, null);
            }

            long timeoutMs = commandTimeout.toMillis();
            long t2 = System.nanoTime();
            try {
                ApiResponse r = client.api("status").get(timeoutMs, TimeUnit.MILLISECONDS);
                if (!r.isOk()) {
                    steps.add(Step.fail("API 执行", t2, "status 返回错误: " + r.trimmed()));
                    return new TestResult(false, steps, null, null);
                }
                steps.add(Step.ok("API 执行", t2, "status 执行成功"));
                status = StatusParser.parse(r.body());
            } catch (Exception e) {
                steps.add(Step.fail("API 执行", t2, "status 执行失败: " + NodeSession.describe(e)));
                return new TestResult(false, steps, null, null);
            }

            long t3 = System.nanoTime();
            try {
                ApiResponse r = client.api("version").get(timeoutMs, TimeUnit.MILLISECONDS);
                version = r.trimmed();
                steps.add(r.isOk() ? Step.ok("获取版本", t3, version) : Step.fail("获取版本", t3, version));
            } catch (Exception e) {
                steps.add(Step.fail("获取版本", t3, NodeSession.describe(e)));
            }

            long t4 = System.nanoTime();
            if (status != null && Boolean.TRUE.equals(status.ready())) {
                steps.add(Step.ok("获取状态", t4, "运行中，当前会话 " + status.sessions() + " / 最大 " + status.maxSessions()));
            } else {
                steps.add(Step.fail("获取状态", t4, "FreeSWITCH 未处于 ready 状态或状态无法解析"));
            }
        } finally {
            client.closeGracefully(Duration.ofSeconds(2)).exceptionally(e -> null);
        }
        boolean success = steps.stream().allMatch(Step::success);
        return new TestResult(success, steps, version, status);
    }

    public record Step(String name, boolean success, long durationMs, String message) {
        static Step ok(String name, long startNanos, String message) {
            return new Step(name, true, (System.nanoTime() - startNanos) / 1_000_000, message);
        }

        static Step fail(String name, long startNanos, String message) {
            return new Step(name, false, (System.nanoTime() - startNanos) / 1_000_000, message);
        }
    }

    public record TestResult(boolean success, List<Step> steps, String version, StatusInfo status) {
    }
}
