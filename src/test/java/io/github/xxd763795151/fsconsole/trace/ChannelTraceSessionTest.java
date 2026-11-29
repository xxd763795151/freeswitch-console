package io.github.xxd763795151.fsconsole.trace;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ChannelTraceSessionTest {

    private static ChannelTraceSession session(String uuid, String caller, String dest, int maxFollowed) {
        return new ChannelTraceSession(1, 1, "n", 1L, "u", uuid, caller, dest, Instant.now().plusSeconds(60), 100, maxFollowed);
    }

    @Test
    void numberCriteriaMustAllMatch() {
        ChannelTraceSession s = session(null, "1001", "8001", 10);
        assertThat(s.matches("a", "a", "1001", "8001")).isTrue();
        assertThat(s.matches("a", "a", "1001", "9999")).isFalse();
        assertThat(s.matches("a", "a", "1002", "8001")).isFalse();
        ChannelTraceSession destOnly = session(null, null, "8001", 10);
        assertThat(destOnly.matches("a", "a", "anyone", "8001")).isTrue();
    }

    @Test
    void followedChannelsAndTheirOtherLegsMatch() {
        ChannelTraceSession s = session(null, null, "8001", 10);
        assertThat(s.follow("leg-a")).isTrue();
        // B 腿的号码可能不同，但 Channel-Call-UUID 指向已跟随的 A 腿
        assertThat(s.matches("leg-b", "leg-a", "0000", "x")).isTrue();
        assertThat(s.matches("leg-c", "leg-c", "0000", "x")).isFalse();
    }

    @Test
    void uuidSessionMatchesChannelAndCallUuid() {
        ChannelTraceSession s = session("u-1", null, null, 10);
        assertThat(s.matches("u-1", null, null, null)).isTrue();
        assertThat(s.matches("u-2", "u-1", null, null)).isTrue();
        assertThat(s.matches("u-2", "u-2", "1001", "8001")).isFalse();
    }

    @Test
    void followLimitIsEnforcedOnce() {
        ChannelTraceSession s = session(null, "1001", null, 2);
        assertThat(s.follow("a")).isTrue();
        assertThat(s.follow("a")).isFalse();
        assertThat(s.follow("b")).isTrue();
        assertThat(s.follow("c")).isFalse();
        assertThat(s.follow("d")).isFalse();
        assertThat(s.followLimitReached).isTrue();
        assertThat(s.notes).hasSize(1);
    }

    @Test
    void newCallsAreNotRecordedAfterFollowLimit() {
        ChannelTraceSession s = session(null, null, "8001", 2);
        // 第一通呼叫：A 腿匹配号码，桥接时跟随 B 腿
        assertThat(s.accept("a1", "a1", "1001", "8001", null)).containsExactly("a1");
        assertThat(s.accept("a1", "a1", "1001", "8001", "b1")).containsExactly("b1");
        // 已跟随的 Channel 继续记录
        assertThat(s.accept("b1", "a1", "0000", "x", null)).isEmpty();
        // 第二通呼叫号码匹配，但跟随数已满：不记录
        assertThat(s.accept("a2", "a2", "1002", "8001", null)).isNull();
        assertThat(s.accept("c", "c", "1001", "9999", null)).isNull();
        assertThat(s.followed).containsExactly("a1", "b1");
    }
}
