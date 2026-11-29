package io.github.xxd763795151.fsconsole.trace;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 一个通话追踪会话（仅内存）。匹配条件：指定 Channel UUID，或主叫 / 被叫号码（同时填写时须同时满足）；
 * 匹配到的 Channel 会被持续跟随（含同一呼叫的其他腿与桥接对端），直到会话结束或跟随数达到上限。
 * 字段由 synchronized(this) 保护。
 */
final class ChannelTraceSession {

    final long id;
    final long nodeId;
    final String nodeName;
    final Long userId;
    final String username;
    final String uuid;
    final String callerNumber;
    final String destinationNumber;
    final Instant startedAt;
    final int maxEvents;
    final int maxFollowed;
    Instant until;
    Instant endedAt;
    String endReason;
    /** 已跟随的 Channel UUID（插入顺序）。 */
    final Set<String> followed = new LinkedHashSet<>();
    /** 已结束（收到 CHANNEL_DESTROY）的 Channel。 */
    final Set<String> destroyed = new LinkedHashSet<>();
    final ArrayDeque<TraceEventView> events = new ArrayDeque<>();
    long seq;
    long evicted;
    long dropped;
    boolean followLimitReached;
    /** 连接中断或事件积压丢弃：期间的事件可能缺失。 */
    boolean incomplete;
    final List<String> notes = new ArrayList<>();

    ChannelTraceSession(long id, long nodeId, String nodeName, Long userId, String username, String uuid,
                        String callerNumber, String destinationNumber, Instant until, int maxEvents, int maxFollowed) {
        this.id = id;
        this.nodeId = nodeId;
        this.nodeName = nodeName;
        this.userId = userId;
        this.username = username;
        this.uuid = uuid;
        this.callerNumber = callerNumber;
        this.destinationNumber = destinationNumber;
        this.startedAt = Instant.now();
        this.until = until;
        this.maxEvents = maxEvents;
        this.maxFollowed = maxFollowed;
    }

    boolean active() {
        return endedAt == null;
    }

    /** 事件是否属于本会话（已跟随的 Channel，或满足初始匹配条件）。 */
    boolean matches(String uniqueId, String callUuid, String caller, String destination) {
        if (uniqueId != null && followed.contains(uniqueId) || callUuid != null && followed.contains(callUuid)) {
            return true;
        }
        if (uuid != null) {
            return uuid.equals(uniqueId) || uuid.equals(callUuid);
        }
        boolean callerOk = callerNumber == null || callerNumber.equals(caller);
        boolean destOk = destinationNumber == null || destinationNumber.equals(destination);
        return callerOk && destOk;
    }

    /**
     * 判断事件是否记录到本会话，并跟随事件中新出现的 Channel（含桥接对端）。
     * 按号码匹配到的新通话在跟随数达到上限后不再记录。
     *
     * @return 新跟随的 Channel（调用方需为其登记过滤）；事件不属于本会话时返回 null
     */
    List<String> accept(String uniqueId, String callUuid, String caller, String destination, String otherLeg) {
        if (!matches(uniqueId, callUuid, caller, destination)) {
            return null;
        }
        boolean tracked = uniqueId != null && followed.contains(uniqueId) || callUuid != null && followed.contains(callUuid);
        List<String> added = new ArrayList<>(2);
        if (follow(uniqueId)) {
            added.add(uniqueId);
            tracked = true;
        }
        if (!tracked) {
            return null;
        }
        if (otherLeg != null && follow(otherLeg)) {
            added.add(otherLeg);
        }
        return added;
    }

    /** 跟随一个 Channel；超过上限时返回 false。 */
    boolean follow(String channelUuid) {
        if (channelUuid == null || followed.contains(channelUuid)) {
            return false;
        }
        if (followed.size() >= maxFollowed) {
            if (!followLimitReached) {
                followLimitReached = true;
                notes.add("跟随的 Channel 数已达上限（" + maxFollowed + "），之后匹配到的新通话不再记录");
            }
            return false;
        }
        followed.add(channelUuid);
        return true;
    }

    void add(TraceEventView event) {
        events.addLast(event);
        while (events.size() > maxEvents) {
            events.pollFirst();
            evicted++;
        }
    }

    long nextSeq() {
        return ++seq;
    }
}
