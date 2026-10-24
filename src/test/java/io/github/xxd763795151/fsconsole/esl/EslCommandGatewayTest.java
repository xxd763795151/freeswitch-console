package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.command.ApiResponse;
import io.github.xxd763795151.esl.command.EslCommand;
import io.github.xxd763795151.esl.protocol.EslMessage;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.node.mapper.NodeGroupMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeGroupRelMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeTagMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeTagRelMapper;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.system.setting.SettingMapper;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class EslCommandGatewayTest {

    /** 可控传输层：记录下发的命令，由测试决定何时完成。 */
    static final class FakeTransport implements EslTransport {
        final List<String> sent = new CopyOnWriteArrayList<>();
        final ConcurrentLinkedQueue<Pending> pending = new ConcurrentLinkedQueue<>();
        volatile boolean ready = true;

        record Pending(String command, CompletableFuture<ApiResponse> future) {
        }

        @Override
        public boolean hasSession(long nodeId) {
            return true;
        }

        @Override
        public boolean isReady(long nodeId) {
            return ready;
        }

        @Override
        public String describeState(long nodeId) {
            return ready ? "在线" : "离线";
        }

        @Override
        public CompletableFuture<ApiResponse> api(long nodeId, String commandLine) {
            sent.add(commandLine);
            CompletableFuture<ApiResponse> f = new CompletableFuture<>();
            pending.add(new Pending(commandLine, f));
            return f;
        }

        @Override
        public CompletableFuture<EslMessage> send(long nodeId, EslCommand command) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }

        void completeAll(String body) {
            Pending p;
            while ((p = pending.poll()) != null) {
                p.future().complete(new ApiResponse(p.command(), body));
            }
        }

        void completeNext(String body) {
            Pending p = pending.poll();
            if (p != null) {
                p.future().complete(new ApiResponse(p.command(), body));
            }
        }
    }

    private FakeTransport transport;
    private SettingsService settings;
    private EslCommandGateway gateway;

    @BeforeEach
    void setUp() {
        transport = new FakeTransport();
        settings = new SettingsService(mock(SettingMapper.class), mock(ApplicationEventPublisher.class));
        NodeDirectory directory = new NodeDirectory(mock(NodeMapper.class), mock(NodeGroupMapper.class),
                mock(NodeGroupRelMapper.class), mock(NodeTagMapper.class), mock(NodeTagRelMapper.class));
        gateway = new EslCommandGateway(transport, settings, directory);
    }

    private void set(String key, String value) {
        // 直接写内存（mapper 为 mock，写库无副作用）
        settings.update(Map.of(key, value));
    }

    @Test
    void coalescesConcurrentIdenticalRequestsAndCaches() {
        List<CompletableFuture<CommandResult>> futures = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            futures.add(gateway.execute(CommandRequest.api(1, "status").cache(Duration.ofSeconds(10)).build()));
        }
        assertThat(transport.sent).containsExactly("status");
        transport.completeAll("UP 0 years");
        futures.forEach(f -> assertThat(f.join().body()).isEqualTo("UP 0 years"));

        CommandResult cached = gateway.execute(CommandRequest.api(1, "status").cache(Duration.ofSeconds(10)).build()).join();
        assertThat(cached.cached()).isTrue();
        assertThat(transport.sent).hasSize(1);

        gateway.invalidate(1, "status");
        gateway.execute(CommandRequest.api(1, "status").cache(Duration.ofSeconds(10)).build());
        assertThat(transport.sent).hasSize(2);
    }

    @Test
    void limitsPerNodeConcurrency() {
        set("dispatch.nodeConcurrency", "2");
        for (int i = 0; i < 5; i++) {
            gateway.execute(CommandRequest.api(1, "cmd" + i).build());
        }
        assertThat(transport.sent).hasSize(2);
        assertThat(gateway.stats(1).queued()).isEqualTo(3);
        transport.completeNext("+OK");
        assertThat(transport.sent).hasSize(3);
        transport.completeAll("+OK");
        transport.completeAll("+OK");
        transport.completeAll("+OK");
        assertThat(transport.sent).hasSize(5);
        assertThat(gateway.globalRunning()).isZero();
    }

    @Test
    void heavyQueriesHaveSeparateLimit() {
        set("dispatch.nodeConcurrency", "3");
        set("dispatch.nodeHeavyConcurrency", "1");
        gateway.execute(CommandRequest.api(1, "show channels as json").heavy().build());
        gateway.execute(CommandRequest.api(1, "show calls as json").heavy().build());
        gateway.execute(CommandRequest.api(1, "status").build());
        // 第二个重查询等待，轻量命令可以越过它先执行
        assertThat(transport.sent).containsExactly("show channels as json", "status");
    }

    @Test
    void interactiveRequestsRunBeforeCollection() {
        set("dispatch.nodeConcurrency", "1");
        gateway.execute(CommandRequest.api(1, "blocker").build());
        gateway.execute(CommandRequest.api(1, "collect").collect().build());
        gateway.execute(CommandRequest.api(1, "user").build());
        transport.completeNext("+OK");
        assertThat(transport.sent).containsExactly("blocker", "user");
    }

    @Test
    void rejectsWhenQueueIsFull() {
        set("dispatch.nodeConcurrency", "1");
        set("dispatch.nodeQueueCapacity", "10");
        for (int i = 0; i < 11; i++) {
            gateway.execute(CommandRequest.api(1, "c" + i).build());
        }
        CompletableFuture<CommandResult> rejected = gateway.execute(CommandRequest.api(1, "overflow").build());
        assertThatThrownBy(rejected::join).isInstanceOf(CompletionException.class)
                .cause().isInstanceOf(BizException.class).hasMessageContaining("队列已满");
        assertThat(gateway.stats(1).rejected()).isEqualTo(1);
    }

    @Test
    void failsFastWhenNodeOffline() {
        transport.ready = false;
        CompletableFuture<CommandResult> f = gateway.execute(CommandRequest.api(1, "status").build());
        assertThatThrownBy(f::join).cause().isInstanceOf(BizException.class).hasMessageContaining("节点");
        assertThat(transport.sent).isEmpty();
    }

    @Test
    void timesOutWithoutClaimingRemoteTermination() {
        CompletableFuture<CommandResult> f = gateway.execute(CommandRequest.api(1, "slow").timeout(Duration.ofMillis(100)).build());
        assertThatThrownBy(f::join).cause().isInstanceOf(BizException.class).hasMessageContaining("可能仍在执行");
        assertThat(gateway.stats(1).failed()).isEqualTo(1);
        assertThat(gateway.stats(1).running()).isZero();
    }

    @Test
    void truncatesLargeResults() {
        set("dispatch.maxResultChars", "10000");
        CompletableFuture<CommandResult> f = gateway.execute(CommandRequest.api(1, "big").build());
        transport.completeAll("x".repeat(20_000));
        CommandResult r = f.join();
        assertThat(r.truncated()).isTrue();
        assertThat(r.body()).hasSize(10_000);
    }

    @Test
    void doesNotCacheFreeswitchErrors() {
        CompletableFuture<CommandResult> f = gateway.execute(CommandRequest.api(1, "sofia xmlstatus").cache(Duration.ofSeconds(30)).build());
        transport.completeAll("-ERR sofia Command not found!");
        assertThat(f.join().ok()).isFalse();
        gateway.execute(CommandRequest.api(1, "sofia xmlstatus").cache(Duration.ofSeconds(30)).build());
        assertThat(transport.sent).hasSize(2);
    }
}
