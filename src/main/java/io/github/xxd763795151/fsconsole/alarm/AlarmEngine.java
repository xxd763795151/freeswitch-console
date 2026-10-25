package io.github.xxd763795151.fsconsole.alarm;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 告警引擎：按 alarm.evalIntervalSec 周期评估已启用的规则。只读取内存运行态（不为告警下发 ESL 命令），
 * 状态机见 {@link AlarmTrack}；评估与告警记录写库在同一单线程中执行，不阻塞 ESL 事件线程。
 * <ul>
 *   <li>数据缺失或过期时不改变状态；</li>
 *   <li>同一 规则 + 节点 + 对象 只有一条活动记录（active_key 唯一约束）；</li>
 *   <li>恢复后冷却期内再次触发时重新打开原记录（occurrence 递增），避免抖动刷屏；</li>
 *   <li>维护窗口内不产生新告警；规则停用 / 删除、节点删除或移出范围时活动告警自动恢复；</li>
 *   <li>写库失败时保留内存状态，下个周期重试，失败原因通过 {@link #status()} 暴露。</li>
 * </ul>
 * 平台启动时加载活动记录继续跟踪。告警只在平台内展示，不对外推送通知。
 */
@Component
public class AlarmEngine {

    private static final Logger log = LoggerFactory.getLogger(AlarmEngine.class);
    public static final String FIRING = "FIRING";
    public static final String RESOLVED = "RESOLVED";
    /** 告警中的观测值变化不大时，最多每 5 分钟写一次 last_seen。 */
    private static final Duration SEEN_PERSIST_INTERVAL = Duration.ofMinutes(5);

    private final AlarmRuleMapper ruleMapper;
    private final AlarmRecordMapper recordMapper;
    private final AlarmMaintenanceService maintenance;
    private final NodeDirectory directory;
    private final NodeRuntimeCache runtimeCache;
    private final SettingsService settings;
    private final JsonMapper json;
    private final Clock clock;
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("alarm-engine").daemon(true).factory());
    /** 跟踪中的状态（只在引擎线程访问）。 */
    private final Map<String, Track> tracks = new HashMap<>();
    private volatile Instant lastEvalAt;
    private volatile long lastEvalMs;
    private volatile String lastError;
    private volatile int trackedCount;
    private volatile boolean stopped;

    public AlarmEngine(AlarmRuleMapper ruleMapper, AlarmRecordMapper recordMapper, AlarmMaintenanceService maintenance,
                       NodeDirectory directory, NodeRuntimeCache runtimeCache, SettingsService settings, JsonMapper json,
                       Clock clock) {
        this.ruleMapper = ruleMapper;
        this.recordMapper = recordMapper;
        this.maintenance = maintenance;
        this.directory = directory;
        this.runtimeCache = runtimeCache;
        this.settings = settings;
        this.json = json;
        this.clock = clock;
    }

    /**
     * @param lastError 最近一次评估或写库失败的原因，正常时为 null
     */
    public record EngineStatus(Instant lastEvalAt, long lastEvalMs, String lastError, int tracked) {
    }

    private static final class Track {
        final long ruleId;
        final long nodeId;
        final String objectKey;
        AlarmTrack.State state;
        Instant pendingSince;
        Instant recoverySince;
        /** 告警中时对应的记录。 */
        AlarmRecordEntity record;
        String lastDisplay;
        Instant lastPersistAt;
        /** 写库失败待重试的恢复原因。 */
        String pendingResolve;

        Track(long ruleId, long nodeId, String objectKey) {
            this.ruleId = ruleId;
            this.nodeId = nodeId;
            this.objectKey = objectKey;
        }

        boolean alarming() {
            return state == AlarmTrack.State.FIRING || state == AlarmTrack.State.RECOVERING;
        }
    }

    // ------------------------------------------------------------------ lifecycle

    @EventListener(ApplicationReadyEvent.class)
    @Order(20)
    public void start() {
        exec.execute(this::loadActive);
        scheduleNext();
    }

    @PreDestroy
    public void stop() {
        stopped = true;
        exec.shutdownNow();
    }

    private void scheduleNext() {
        if (stopped) {
            return;
        }
        try {
            exec.schedule(this::tick, settings.intValue(Setting.ALARM_EVAL_INTERVAL_SEC), TimeUnit.SECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // 正在停止
        }
    }

    private void tick() {
        try {
            evaluate();
        } catch (RuntimeException e) {
            lastError = "告警评估失败: " + e.getMessage();
            log.warn("告警评估失败: {}", e.getMessage());
        } finally {
            scheduleNext();
        }
    }

    /** 立即评估一次并等待完成（运维排查与测试使用）。 */
    public void evaluateNow() {
        try {
            exec.submit(this::evaluate).get(60, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof RuntimeException re ? re : new IllegalStateException(e.getCause());
        } catch (Exception e) {
            throw new IllegalStateException("告警评估未完成: " + e.getMessage(), e);
        }
    }

    public EngineStatus status() {
        return new EngineStatus(lastEvalAt, lastEvalMs, lastError, trackedCount);
    }

    /** 加载平台重启前的活动告警，继续按条件跟踪与恢复。 */
    void loadActive() {
        try {
            for (AlarmRecordEntity r : recordMapper.selectList(Wrappers.<AlarmRecordEntity>lambdaQuery()
                    .eq(AlarmRecordEntity::getStatus, FIRING))) {
                Track t = new Track(r.getRuleId(), r.getNodeId(), r.getObjectKey());
                t.state = AlarmTrack.State.FIRING;
                t.pendingSince = instant(r.getPendingSince() != null ? r.getPendingSince() : r.getFiredAt());
                t.record = r;
                t.lastDisplay = r.getLastValue();
                t.lastPersistAt = clock.instant();
                tracks.put(key(r.getRuleId(), r.getNodeId(), r.getObjectKey()), t);
            }
            trackedCount = tracks.size();
        } catch (RuntimeException e) {
            lastError = "加载活动告警失败: " + e.getMessage();
            log.warn("加载活动告警失败: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ evaluation（引擎线程）

    private void evaluate() {
        long start = System.nanoTime();
        Instant now = clock.instant();
        Instant systemNow = Instant.now();
        List<AlarmRuleEntity> rules = ruleMapper.selectList(Wrappers.<AlarmRuleEntity>lambdaQuery()
                .eq(AlarmRuleEntity::getEnabled, true));
        Set<Long> inMaintenance = maintenance.activeNodeIds();
        Map<Long, NodeInfo> nodes = new HashMap<>();
        directory.all().forEach(n -> nodes.put(n.id(), n));
        Set<String> seen = new HashSet<>();
        String error = null;

        for (AlarmRuleEntity rule : rules) {
            AlarmType type = typeOf(rule.getAlarmType());
            if (type == null) {
                continue;
            }
            AlarmConditions.Threshold threshold = threshold(rule);
            for (NodeInfo node : nodesInScope(rule, nodes)) {
                if (!node.enabled()) {
                    continue;
                }
                String prefix = rule.getId() + "|" + node.id() + "|";
                AlarmConditions.Evaluation ev = AlarmConditions.evaluate(type, threshold, input(node, rule, prefix, systemNow));
                if (ev.missing()) {
                    // 数据缺失：保持现状
                    tracks.keySet().stream().filter(k -> k.startsWith(prefix)).forEach(seen::add);
                    continue;
                }
                Set<String> observed = new HashSet<>();
                for (AlarmConditions.Observation o : ev.observations()) {
                    String key = prefix + o.objectKey();
                    seen.add(key);
                    observed.add(key);
                    error = firstError(error, step(key, rule, node, o, inMaintenance.contains(node.id()), now));
                }
                for (Map.Entry<String, Track> e : List.copyOf(tracks.entrySet())) {
                    if (e.getKey().startsWith(prefix) && !observed.contains(e.getKey())) {
                        seen.add(e.getKey());
                        error = firstError(error, drop(e.getKey(), e.getValue(), "告警对象已不存在（例如网关已删除或 Profile 未运行）", now));
                    }
                }
            }
        }
        // 未参与本次评估的跟踪：规则停用 / 删除、节点删除 / 禁用或移出规则范围
        Map<Long, AlarmRuleEntity> enabledRules = new HashMap<>();
        rules.forEach(r -> enabledRules.put(r.getId(), r));
        for (Map.Entry<String, Track> e : List.copyOf(tracks.entrySet())) {
            if (!seen.contains(e.getKey())) {
                Track t = e.getValue();
                NodeInfo node = nodes.get(t.nodeId);
                String reason = !enabledRules.containsKey(t.ruleId) ? "规则已停用或删除"
                        : node == null ? "节点已删除" : !node.enabled() ? "节点已禁用" : "节点不在规则范围内";
                error = firstError(error, drop(e.getKey(), t, reason, now));
            }
        }
        trackedCount = tracks.size();
        lastEvalAt = now;
        lastEvalMs = (System.nanoTime() - start) / 1_000_000;
        lastError = error;
    }

    /** @return 写库失败原因，成功为 null */
    private String step(String key, AlarmRuleEntity rule, NodeInfo node, AlarmConditions.Observation o, boolean suppressed,
                        Instant now) {
        Track t = tracks.get(key);
        if (t != null && t.pendingResolve != null) {
            // 上次恢复写库失败：先完成恢复
            return resolve(key, t, t.pendingResolve, now);
        }
        AlarmTrack.Transition tr = AlarmTrack.next(t == null ? null : t.state, t == null ? null : t.pendingSince,
                t == null ? null : t.recoverySince, o, nz(rule.getDurationSec()), nz(rule.getRecoverySec()), suppressed, now);
        switch (tr.action()) {
            case FIRE -> {
                if (t == null) {
                    t = new Track(rule.getId(), node.id(), o.objectKey());
                    tracks.put(key, t);
                }
                t.state = AlarmTrack.State.PENDING;
                t.pendingSince = tr.pendingSince();
                try {
                    t.record = fire(key, rule, node, o, tr.pendingSince(), now);
                } catch (RuntimeException e) {
                    // 保持待触发，下个周期重试
                    return "写入告警失败: " + e.getMessage();
                }
                t.state = AlarmTrack.State.FIRING;
                t.recoverySince = null;
                t.lastDisplay = o.display();
                t.lastPersistAt = now;
                return null;
            }
            case RESOLVE -> {
                return resolve(key, t, "条件已恢复（" + o.display() + "）", now);
            }
            default -> {
                if (tr.state() == null) {
                    tracks.remove(key);
                    return null;
                }
                if (t == null) {
                    t = new Track(rule.getId(), node.id(), o.objectKey());
                    tracks.put(key, t);
                }
                t.state = tr.state();
                t.pendingSince = tr.pendingSince();
                t.recoverySince = tr.recoverySince();
                if (t.alarming() && t.record != null
                        && (!o.display().equals(t.lastDisplay) || t.lastPersistAt.plus(SEEN_PERSIST_INTERVAL).isBefore(now))) {
                    try {
                        recordMapper.update(null, Wrappers.<AlarmRecordEntity>lambdaUpdate()
                                .eq(AlarmRecordEntity::getId, t.record.getId())
                                .set(AlarmRecordEntity::getLastValue, o.display())
                                .set(AlarmRecordEntity::getMessage, MaskUtils.truncate(o.message(), 1000))
                                .set(AlarmRecordEntity::getLastSeenAt, local(now)));
                        t.lastDisplay = o.display();
                        t.lastPersistAt = now;
                    } catch (RuntimeException e) {
                        return "更新告警失败: " + e.getMessage();
                    }
                }
                return null;
            }
        }
    }

    /** 停止跟踪：告警中的记录按 reason 恢复，待触发的直接丢弃。 */
    private String drop(String key, Track t, String reason, Instant now) {
        if (t.alarming() && t.record != null) {
            return resolve(key, t, reason, now);
        }
        tracks.remove(key);
        return null;
    }

    private String resolve(String key, Track t, String reason, Instant now) {
        if (t == null || t.record == null) {
            tracks.remove(key);
            return null;
        }
        AlarmRecordEntity r = t.record;
        long seconds = r.getFiredAt() == null ? 0 : Math.max(0, Duration.between(instant(r.getFiredAt()), now).toSeconds());
        try {
            recordMapper.update(null, Wrappers.<AlarmRecordEntity>lambdaUpdate()
                    .eq(AlarmRecordEntity::getId, r.getId())
                    .set(AlarmRecordEntity::getStatus, RESOLVED)
                    .set(AlarmRecordEntity::getActiveKey, null)
                    .set(AlarmRecordEntity::getResolvedAt, local(now))
                    .set(AlarmRecordEntity::getResolveReason, MaskUtils.truncate(reason, 500))
                    .set(AlarmRecordEntity::getDurationSec, seconds)
                    .set(AlarmRecordEntity::getLastSeenAt, local(now)));
        } catch (RuntimeException e) {
            t.pendingResolve = reason;
            return "恢复告警失败: " + e.getMessage();
        }
        tracks.remove(key);
        return null;
    }

    /** 触发：冷却期内恢复过的同一对象重新打开原记录，否则新建。 */
    private AlarmRecordEntity fire(String key, AlarmRuleEntity rule, NodeInfo node, AlarmConditions.Observation o,
                                   Instant pendingSince, Instant now) {
        String activeKey = MaskUtils.truncate(key, 400);
        LocalDateTime nowL = local(now);
        int cooldown = nz(rule.getCooldownMin());
        if (cooldown > 0) {
            List<AlarmRecordEntity> recent = recordMapper.selectPage(Page.of(1, 1, false), Wrappers.<AlarmRecordEntity>lambdaQuery()
                    .eq(AlarmRecordEntity::getRuleId, rule.getId())
                    .eq(AlarmRecordEntity::getNodeId, node.id())
                    .eq(AlarmRecordEntity::getObjectKey, o.objectKey())
                    .eq(AlarmRecordEntity::getStatus, RESOLVED)
                    .ge(AlarmRecordEntity::getResolvedAt, nowL.minusMinutes(cooldown))
                    .orderByDesc(AlarmRecordEntity::getResolvedAt)).getRecords();
            if (!recent.isEmpty()) {
                AlarmRecordEntity r = recent.getFirst();
                int occurrence = nz(r.getOccurrence()) + 1;
                LambdaUpdateWrapper<AlarmRecordEntity> w = Wrappers.<AlarmRecordEntity>lambdaUpdate()
                        .eq(AlarmRecordEntity::getId, r.getId())
                        .eq(AlarmRecordEntity::getStatus, RESOLVED)
                        .set(AlarmRecordEntity::getStatus, FIRING)
                        .set(AlarmRecordEntity::getActiveKey, activeKey)
                        .set(AlarmRecordEntity::getOccurrence, occurrence)
                        .set(AlarmRecordEntity::getSeverity, rule.getSeverity())
                        .set(AlarmRecordEntity::getMessage, MaskUtils.truncate(o.message(), 1000))
                        .set(AlarmRecordEntity::getLastValue, o.display())
                        .set(AlarmRecordEntity::getLastSeenAt, nowL)
                        .set(AlarmRecordEntity::getResolvedAt, null)
                        .set(AlarmRecordEntity::getResolveReason, null)
                        .set(AlarmRecordEntity::getDurationSec, null)
                        .set(AlarmRecordEntity::getAcked, false)
                        .set(AlarmRecordEntity::getAckedBy, null)
                        .set(AlarmRecordEntity::getAckedAt, null)
                        .set(AlarmRecordEntity::getAckComment, null);
                try {
                    if (recordMapper.update(null, w) == 1) {
                        return recordMapper.selectById(r.getId());
                    }
                } catch (DuplicateKeyException e) {
                    return adopt(activeKey);
                }
            }
        }
        AlarmRecordEntity r = new AlarmRecordEntity();
        r.setActiveKey(activeKey);
        r.setRuleId(rule.getId());
        r.setRuleName(rule.getName());
        r.setAlarmType(rule.getAlarmType());
        r.setSeverity(rule.getSeverity());
        r.setNodeId(node.id());
        r.setNodeName(node.name());
        r.setObjectKey(o.objectKey());
        r.setStatus(FIRING);
        r.setMessage(MaskUtils.truncate(o.message(), 1000));
        r.setTriggerValue(o.display());
        r.setLastValue(o.display());
        r.setOccurrence(1);
        r.setPendingSince(local(pendingSince));
        r.setFiredAt(nowL);
        r.setLastSeenAt(nowL);
        r.setAcked(false);
        try {
            recordMapper.insert(r);
            return r;
        } catch (DuplicateKeyException e) {
            // 数据库中已有该对象的活动记录（例如内存状态丢失）：接管
            return adopt(activeKey);
        }
    }

    private AlarmRecordEntity adopt(String activeKey) {
        AlarmRecordEntity existing = recordMapper.selectOne(Wrappers.<AlarmRecordEntity>lambdaQuery()
                .eq(AlarmRecordEntity::getActiveKey, activeKey));
        if (existing == null) {
            throw new IllegalStateException("活动告警冲突且无法加载: " + activeKey);
        }
        return existing;
    }

    // ------------------------------------------------------------------ inputs

    private AlarmConditions.Input input(NodeInfo node, AlarmRuleEntity rule, String prefix, Instant systemNow) {
        Set<String> known = new LinkedHashSet<>(runtimeCache.knownProfiles(node.id()));
        if (AlarmType.PROFILE_ABNORMAL.name().equals(rule.getAlarmType())) {
            // 平台重启后内存中的“曾运行 Profile”为空：告警中的 Profile 仍按曾运行处理，直到其恢复运行
            tracks.forEach((k, t) -> {
                if (k.startsWith(prefix) && t.alarming()) {
                    known.add(t.objectKey);
                }
            });
        }
        return new AlarmConditions.Input(node.name(), runtimeCache.snapshot(node.id()), runtimeCache.gateways(node.id()), known,
                maxAge(Setting.COLLECT_STATUS_SEC, 90), maxAge(Setting.COLLECT_COUNT_SEC, 60),
                maxAge(Setting.COLLECT_SOFIA_SEC, 180), maxAge(Setting.COLLECT_GATEWAY_SEC, 180), systemNow);
    }

    /** 数据有效期：采集周期的 3 倍，不少于 floorSec。 */
    private Duration maxAge(Setting interval, int floorSec) {
        return Duration.ofSeconds(Math.max(floorSec, 3L * settings.intValue(interval)));
    }

    private List<NodeInfo> nodesInScope(AlarmRuleEntity rule, Map<Long, NodeInfo> nodes) {
        String scope = rule.getScopeType() == null ? "ALL" : rule.getScopeType();
        return switch (scope) {
            case "NODE" -> rule.getScopeId() == null || !nodes.containsKey(rule.getScopeId()) ? List.of()
                    : List.of(nodes.get(rule.getScopeId()));
            case "GROUP" -> rule.getScopeId() == null ? List.of()
                    : directory.nodeIdsInGroup(rule.getScopeId()).stream().map(nodes::get).filter(java.util.Objects::nonNull).toList();
            default -> new ArrayList<>(nodes.values());
        };
    }

    AlarmConditions.Threshold threshold(AlarmRuleEntity rule) {
        AlarmType.ThresholdMode mode;
        try {
            mode = AlarmType.ThresholdMode.valueOf(rule.getThresholdMode());
        } catch (RuntimeException e) {
            mode = AlarmType.ThresholdMode.NONE;
        }
        return new AlarmConditions.Threshold(mode, rule.getThresholdValue(), rule.getRecoveryValue(), objects(rule.getParams()));
    }

    /** 规则参数中的 objects（限定的网关 / Profile 名）。 */
    Set<String> objects(String params) {
        if (params == null || params.isBlank()) {
            return Set.of();
        }
        try {
            JsonNode node = json.readTree(params).path("objects");
            Set<String> result = new LinkedHashSet<>();
            node.forEach(n -> result.add(n.asString()));
            return result;
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    static AlarmType typeOf(String name) {
        try {
            return AlarmType.valueOf(name);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String key(long ruleId, long nodeId, String objectKey) {
        return ruleId + "|" + nodeId + "|" + objectKey;
    }

    private Instant instant(LocalDateTime t) {
        return t.atZone(clock.getZone()).toInstant();
    }

    private LocalDateTime local(Instant t) {
        return LocalDateTime.ofInstant(t, clock.getZone());
    }

    private static String firstError(String current, String next) {
        return current != null ? current : next;
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
