package io.github.xxd763795151.fsconsole.siptest;

import java.time.LocalDateTime;

/**
 * 测试任务的接口视图。
 *
 * @param stage SUBMITTED 命令已提交 / ESTABLISHED 呼叫已建立（A 端已接听）/ FINISHED 测试已结束
 */
public record SipTestView(long id, String type, String phase, String result, boolean active, boolean unconfirmed,
                          String stage, String resultMsg, Long userId, String username, long nodeId, String nodeName,
                          Leg a, Leg b, String audio, Integer loops, Integer playedCount, Integer maxDurationSec,
                          String callerIdName, String callerIdNumber, String jobUuid, LocalDateTime bridgedAt,
                          LocalDateTime startedAt, LocalDateTime endedAt, Long durationMs) {

    public record Leg(String profile, String user, String contact, String callId, String uuid, Integer ringTimeoutSec,
                      LocalDateTime answeredAt, String hangupCause, String detail) {
    }

    static SipTestView of(SipTestTaskEntity t, boolean active) {
        Leg a = new Leg(t.getAProfile(), t.getAUser(), t.getAContact(), t.getACallId(), t.getUuidA(), t.getRingTimeoutA(),
                t.getAAnsweredAt(), t.getAHangupCause(), t.getADetail());
        Leg b = t.getUuidB() == null ? null : new Leg(t.getBProfile(), t.getBUser(), t.getBContact(), t.getBCallId(),
                t.getUuidB(), t.getRingTimeoutB(), t.getBAnsweredAt(), t.getBHangupCause(), t.getBDetail());
        String stage = t.getResult() != null ? "FINISHED" : t.getAAnsweredAt() != null ? "ESTABLISHED" : "SUBMITTED";
        return new SipTestView(t.getId(), t.getTestType(), t.getPhase(), t.getResult(), active,
                Boolean.TRUE.equals(t.getUnconfirmed()), stage, t.getResultMsg(), t.getUserId(), t.getUsername(),
                t.getNodeId(), t.getNodeName(), a, b, t.getAudio(), t.getLoops(), t.getPlayedCount(), t.getMaxDurationSec(),
                t.getCallerIdName(), t.getCallerIdNumber(), t.getJobUuid(), t.getBridgedAt(), t.getStartedAt(),
                t.getEndedAt(), t.getDurationMs());
    }
}
