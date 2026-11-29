package io.github.xxd763795151.fsconsole.alarm;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 告警规则管理。预置规则可调整阈值、级别、范围与启停，不能删除或修改类型。
 * 规则范围为指定节点 / 分组时需要对该节点 / 分组有访问权限，全部节点范围需要可访问全部节点。
 */
@Service
public class AlarmRuleService {

    private static final int MAX_SECONDS = 86400;
    private static final int MAX_COOLDOWN_MIN = 1440;
    private static final int MAX_OBJECTS = 100;

    private final AlarmRuleMapper mapper;
    private final AlarmEngine engine;
    private final NodeDirectory directory;
    private final NodeAccessService access;
    private final JsonMapper json;
    private final Clock clock;

    public AlarmRuleService(AlarmRuleMapper mapper, AlarmEngine engine, NodeDirectory directory, NodeAccessService access,
                            JsonMapper json, Clock clock) {
        this.mapper = mapper;
        this.engine = engine;
        this.directory = directory;
        this.access = access;
        this.json = json;
        this.clock = clock;
    }

    public record RuleRequest(String name, String alarmType, String severity, Boolean enabled, String scopeType,
                              Long scopeId, Double thresholdValue, String thresholdMode, Double recoveryValue,
                              Integer durationSec, Integer recoverySec, Integer cooldownMin, List<String> objects,
                              String description) {
    }

    public record RuleView(long id, String name, String alarmType, String typeLabel, String objectKind, String severity,
                           boolean enabled, boolean builtin, String scopeType, Long scopeId, String scopeLabel,
                           Double thresholdValue, String thresholdMode, Double recoveryValue, int durationSec,
                           int recoverySec, int cooldownMin, List<String> objects, String description,
                           String createdByName, LocalDateTime createdAt, String updatedByName, LocalDateTime updatedAt) {
    }

    public record TypeView(String type, String label, String objectKind, boolean numeric, List<String> modes,
                           Double defaultThreshold, Double defaultRecovery, int defaultDurationSec,
                           boolean objectFilterable, String description) {
    }

    public List<TypeView> types() {
        List<TypeView> list = new ArrayList<>();
        for (AlarmType t : AlarmType.values()) {
            list.add(new TypeView(t.name(), t.label(), t.objectKind(), t.numeric(), t.modes().stream().map(Enum::name).toList(),
                    t.defaultThreshold(), t.defaultRecovery(), t.defaultDurationSec(), t.objectFilterable(), t.description()));
        }
        return list;
    }

    public List<RuleView> list() {
        return mapper.selectList(Wrappers.<AlarmRuleEntity>lambdaQuery()
                        .orderByDesc(AlarmRuleEntity::getBuiltin).orderByAsc(AlarmRuleEntity::getId))
                .stream().map(this::view).toList();
    }

    @Audited(value = "ALARM_RULE_CREATE", target = "#req.name()")
    public RuleView create(LoginUser user, RuleRequest req) {
        AlarmRuleEntity e = new AlarmRuleEntity();
        e.setBuiltin(false);
        apply(user, e, req, true);
        LocalDateTime now = LocalDateTime.now(clock);
        e.setCreatedByName(user.getUsername());
        e.setCreatedAt(now);
        e.setUpdatedByName(user.getUsername());
        e.setUpdatedAt(now);
        try {
            mapper.insert(e);
        } catch (DuplicateKeyException ex) {
            throw BizException.conflict("规则名称已存在");
        }
        AuditContext.result(describe(e));
        return view(e);
    }

    @Audited(value = "ALARM_RULE_UPDATE", target = "'#' + #id")
    public RuleView update(LoginUser user, long id, RuleRequest req) {
        AlarmRuleEntity e = load(id);
        checkScope(user, e.getScopeType(), e.getScopeId());
        if (Boolean.TRUE.equals(e.getBuiltin()) && req.alarmType() != null && !req.alarmType().equals(e.getAlarmType())) {
            throw BizException.badRequest("预置规则不能修改告警类型");
        }
        apply(user, e, req, false);
        e.setUpdatedByName(user.getUsername());
        e.setUpdatedAt(LocalDateTime.now(clock));
        try {
            mapper.updateById(e);
        } catch (DuplicateKeyException ex) {
            throw BizException.conflict("规则名称已存在");
        }
        AuditContext.target(e.getName() + " #" + id);
        AuditContext.result(describe(e));
        return view(e);
    }

    @Audited(value = "ALARM_RULE_ENABLE", target = "'#' + #id", detail = "#enabled ? '启用' : '停用'")
    public RuleView setEnabled(LoginUser user, long id, boolean enabled) {
        AlarmRuleEntity e = load(id);
        checkScope(user, e.getScopeType(), e.getScopeId());
        e.setEnabled(enabled);
        e.setUpdatedByName(user.getUsername());
        e.setUpdatedAt(LocalDateTime.now(clock));
        mapper.updateById(e);
        AuditContext.target(e.getName() + " #" + id);
        AuditContext.result(enabled ? "已启用" : "已停用，活动告警将在下次评估时恢复");
        return view(e);
    }

    /** 删除规则；其活动告警在下次评估时以“规则已停用或删除”恢复，历史记录保留。 */
    @Audited(value = "ALARM_RULE_DELETE", target = "'#' + #id")
    public void delete(LoginUser user, long id) {
        AlarmRuleEntity e = load(id);
        if (Boolean.TRUE.equals(e.getBuiltin())) {
            throw BizException.badRequest("预置规则不能删除，可以停用");
        }
        checkScope(user, e.getScopeType(), e.getScopeId());
        mapper.deleteById(id);
        AuditContext.target(e.getName() + " #" + id);
    }

    // ------------------------------------------------------------------ validation

    private void apply(LoginUser user, AlarmRuleEntity e, RuleRequest req, boolean creating) {
        if (req == null) {
            throw BizException.badRequest("请求不能为空");
        }
        String name = req.name() == null ? null : req.name().trim();
        if (!StringUtils.hasText(name) || name.length() > 64) {
            throw BizException.badRequest("规则名称不能为空且不超过 64 字符");
        }
        Validators.safeText(name, "规则名称", 64);
        AlarmType type = AlarmEngine.typeOf(creating ? req.alarmType() : req.alarmType() == null ? e.getAlarmType() : req.alarmType());
        if (type == null) {
            throw BizException.badRequest("不支持的告警类型: " + req.alarmType());
        }
        AlarmSeverity severity;
        try {
            severity = AlarmSeverity.valueOf(req.severity());
        } catch (RuntimeException ex) {
            throw BizException.badRequest("告警级别只能是 INFO / WARNING / CRITICAL");
        }
        String scopeType = req.scopeType() == null ? "ALL" : req.scopeType();
        Long scopeId = req.scopeId();
        switch (scopeType) {
            case "ALL" -> scopeId = null;
            case "NODE" -> {
                if (scopeId == null || directory.find(scopeId).isEmpty()) {
                    throw BizException.badRequest("请选择存在的节点");
                }
            }
            case "GROUP" -> {
                if (scopeId == null || directory.group(scopeId).isEmpty()) {
                    throw BizException.badRequest("请选择存在的节点分组");
                }
            }
            default -> throw BizException.badRequest("规则范围只能是 ALL / GROUP / NODE");
        }
        checkScope(user, scopeType, scopeId);
        AlarmType.ThresholdMode mode;
        try {
            mode = req.thresholdMode() == null ? type.modes().getFirst() : AlarmType.ThresholdMode.valueOf(req.thresholdMode());
        } catch (RuntimeException ex) {
            throw BizException.badRequest("不支持的阈值模式: " + req.thresholdMode());
        }
        if (!type.modes().contains(mode)) {
            throw BizException.badRequest(type.label() + " 只支持阈值模式 " + type.modes());
        }
        Double threshold = null;
        Double recovery = null;
        if (type.numeric()) {
            threshold = req.thresholdValue();
            recovery = req.recoveryValue();
            if (threshold == null || threshold.isNaN() || threshold <= 0) {
                throw BizException.badRequest("请填写大于 0 的阈值");
            }
            if (mode == AlarmType.ThresholdMode.PERCENT && threshold > 100) {
                throw BizException.badRequest("百分比阈值不能超过 100");
            }
            if (recovery != null && (recovery.isNaN() || recovery < 0 || recovery > threshold)) {
                throw BizException.badRequest("恢复值应在 0 与阈值之间（低于恢复值才视为恢复）");
            }
        }
        int duration = range(req.durationSec(), type.defaultDurationSec(), MAX_SECONDS, "持续时间");
        int recoverySec = range(req.recoverySec(), 0, MAX_SECONDS, "恢复持续时间");
        int cooldown = range(req.cooldownMin(), 0, MAX_COOLDOWN_MIN, "冷却时间");
        String params = null;
        if (req.objects() != null && !req.objects().isEmpty()) {
            if (!type.objectFilterable()) {
                throw BizException.badRequest(type.label() + " 不支持限定对象");
            }
            Set<String> objects = new LinkedHashSet<>();
            for (String o : req.objects()) {
                if (StringUtils.hasText(o)) {
                    objects.add(Validators.safeText(o.trim(), "对象名称", 255));
                }
            }
            if (objects.size() > MAX_OBJECTS) {
                throw BizException.badRequest("限定对象最多 " + MAX_OBJECTS + " 个");
            }
            if (!objects.isEmpty()) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("objects", List.copyOf(objects));
                params = json.writeValueAsString(p);
                if (params.length() > 2000) {
                    throw BizException.badRequest("限定对象内容过长");
                }
            }
        }
        String description = req.description() == null ? null : req.description().trim();
        if (description != null && description.length() > 500) {
            throw BizException.badRequest("说明不超过 500 字符");
        }
        e.setName(name);
        e.setAlarmType(type.name());
        e.setSeverity(severity.name());
        e.setEnabled(req.enabled() == null ? (creating || Boolean.TRUE.equals(e.getEnabled())) : req.enabled());
        e.setScopeType(scopeType);
        e.setScopeId(scopeId);
        e.setThresholdMode(mode.name());
        e.setThresholdValue(threshold);
        e.setRecoveryValue(recovery);
        e.setDurationSec(duration);
        e.setRecoverySec(recoverySec);
        e.setCooldownMin(cooldown);
        e.setParams(params);
        e.setDescription(description);
    }

    private static int range(Integer value, int def, int max, String field) {
        int v = value == null ? def : value;
        if (v < 0 || v > max) {
            throw BizException.badRequest(field + "范围为 0 ~ " + max);
        }
        return v;
    }

    /** 规则范围的管理权限：指定节点需能访问该节点；分组需属于用户的分组；全部节点需可访问全部节点。 */
    private void checkScope(LoginUser user, String scopeType, Long scopeId) {
        if (user.isAllNodes()) {
            return;
        }
        switch (scopeType == null ? "ALL" : scopeType) {
            case "NODE" -> {
                if (scopeId == null || !access.canAccess(user, scopeId)) {
                    throw BizException.forbidden("无权管理该节点的告警规则");
                }
            }
            case "GROUP" -> {
                if (scopeId == null || !user.getGroupIds().contains(scopeId)) {
                    throw BizException.forbidden("无权管理该分组的告警规则");
                }
            }
            default -> throw BizException.forbidden("全部节点范围的告警规则需要可访问全部节点");
        }
    }

    private AlarmRuleEntity load(long id) {
        AlarmRuleEntity e = mapper.selectById(id);
        if (e == null) {
            throw BizException.notFound("告警规则不存在");
        }
        return e;
    }

    private static String describe(AlarmRuleEntity e) {
        return e.getAlarmType() + " " + e.getSeverity() + (Boolean.TRUE.equals(e.getEnabled()) ? " 启用" : " 停用")
                + (e.getThresholdValue() == null ? "" : " 阈值 " + e.getThresholdValue() + " " + e.getThresholdMode())
                + " 持续 " + e.getDurationSec() + "s";
    }

    RuleView view(AlarmRuleEntity e) {
        AlarmType type = AlarmEngine.typeOf(e.getAlarmType());
        String scopeLabel = switch (e.getScopeType() == null ? "ALL" : e.getScopeType()) {
            case "NODE" -> "节点 " + (e.getScopeId() == null ? "-" : directory.nameOf(e.getScopeId()));
            case "GROUP" -> "分组 " + (e.getScopeId() == null ? "-"
                    : directory.group(e.getScopeId()).map(g -> g.getName()).orElse("#" + e.getScopeId()));
            default -> "全部节点";
        };
        return new RuleView(e.getId(), e.getName(), e.getAlarmType(), type == null ? e.getAlarmType() : type.label(),
                type == null ? "-" : type.objectKind(), e.getSeverity(), Boolean.TRUE.equals(e.getEnabled()),
                Boolean.TRUE.equals(e.getBuiltin()), e.getScopeType(), e.getScopeId(), scopeLabel, e.getThresholdValue(),
                e.getThresholdMode(), e.getRecoveryValue(), nz(e.getDurationSec()), nz(e.getRecoverySec()), nz(e.getCooldownMin()),
                List.copyOf(engine.objects(e.getParams())), e.getDescription(), e.getCreatedByName(), e.getCreatedAt(),
                e.getUpdatedByName(), e.getUpdatedAt());
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
