package io.github.xxd763795151.fsconsole.alarm;

import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 告警：查看需要 alarm:view，确认、规则维护与维护窗口需要 alarm:manage；记录与维护窗口按节点范围过滤和校验。
 */
@RestController
@RequestMapping("/api/alarms")
public class AlarmController {

    private final AlarmQueryService queries;
    private final AlarmRuleService rules;
    private final AlarmMaintenanceService maintenance;
    private final NodeAccessService access;

    public AlarmController(AlarmQueryService queries, AlarmRuleService rules, AlarmMaintenanceService maintenance,
                           NodeAccessService access) {
        this.queries = queries;
        this.rules = rules;
        this.maintenance = maintenance;
        this.access = access;
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('alarm:view')")
    public Result<AlarmQueryService.Summary> summary() {
        return Result.ok(queries.summary(access.accessibleNodeIds(SecurityUtils.currentUser())));
    }

    @GetMapping("/active")
    @PreAuthorize("hasAuthority('alarm:view')")
    public Result<List<AlarmQueryService.RecordView>> active(@RequestParam(required = false) Long nodeId) {
        if (nodeId != null) {
            access.check(nodeId);
        }
        return Result.ok(queries.active(access.accessibleNodeIds(SecurityUtils.currentUser()), nodeId));
    }

    @GetMapping("/records")
    @PreAuthorize("hasAuthority('alarm:view')")
    public Result<PageResult<AlarmQueryService.RecordView>> records(
            @RequestParam(defaultValue = "1") long page, @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String status, @RequestParam(required = false) String severity,
            @RequestParam(required = false) String alarmType, @RequestParam(required = false) Long nodeId,
            @RequestParam(required = false) Long ruleId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to) {
        if (nodeId != null) {
            access.check(nodeId);
        }
        return Result.ok(queries.records(new AlarmQueryService.RecordQuery(page, size, status, severity, alarmType, nodeId,
                ruleId, from, to), access.accessibleNodeIds(SecurityUtils.currentUser())));
    }

    @PostMapping("/records/{id}/ack")
    @PreAuthorize("hasAuthority('alarm:manage')")
    public Result<AlarmQueryService.RecordView> ack(@PathVariable long id, @RequestBody(required = false) AckBody body) {
        access.check(queries.nodeOf(id));
        return Result.ok(queries.ack(SecurityUtils.currentUser(), id, body == null ? null : body.comment()));
    }

    @GetMapping("/rule-types")
    @PreAuthorize("hasAuthority('alarm:view')")
    public Result<List<AlarmRuleService.TypeView>> ruleTypes() {
        return Result.ok(rules.types());
    }

    @GetMapping("/rules")
    @PreAuthorize("hasAuthority('alarm:view')")
    public Result<List<AlarmRuleService.RuleView>> rules() {
        return Result.ok(rules.list());
    }

    @PostMapping("/rules")
    @PreAuthorize("hasAuthority('alarm:manage')")
    public Result<AlarmRuleService.RuleView> createRule(@RequestBody AlarmRuleService.RuleRequest body) {
        return Result.ok(rules.create(SecurityUtils.currentUser(), body));
    }

    @PutMapping("/rules/{id}")
    @PreAuthorize("hasAuthority('alarm:manage')")
    public Result<AlarmRuleService.RuleView> updateRule(@PathVariable long id, @RequestBody AlarmRuleService.RuleRequest body) {
        return Result.ok(rules.update(SecurityUtils.currentUser(), id, body));
    }

    @PostMapping("/rules/{id}/enable")
    @PreAuthorize("hasAuthority('alarm:manage')")
    public Result<AlarmRuleService.RuleView> enableRule(@PathVariable long id) {
        return Result.ok(rules.setEnabled(SecurityUtils.currentUser(), id, true));
    }

    @PostMapping("/rules/{id}/disable")
    @PreAuthorize("hasAuthority('alarm:manage')")
    public Result<AlarmRuleService.RuleView> disableRule(@PathVariable long id) {
        return Result.ok(rules.setEnabled(SecurityUtils.currentUser(), id, false));
    }

    @DeleteMapping("/rules/{id}")
    @PreAuthorize("hasAuthority('alarm:manage')")
    public Result<Void> deleteRule(@PathVariable long id) {
        rules.delete(SecurityUtils.currentUser(), id);
        return Result.ok();
    }

    @GetMapping("/maintenance")
    @PreAuthorize("hasAuthority('alarm:view')")
    public Result<PageResult<AlarmMaintenanceService.MaintenanceView>> maintenance(
            @RequestParam(defaultValue = "1") long page, @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) Long nodeId, @RequestParam(defaultValue = "false") boolean active) {
        if (nodeId != null) {
            access.check(nodeId);
        }
        return Result.ok(maintenance.list(page, size, nodeId, active, access.accessibleNodeIds(SecurityUtils.currentUser())));
    }

    @PostMapping("/maintenance")
    @PreAuthorize("hasAuthority('alarm:manage')")
    public Result<AlarmMaintenanceService.MaintenanceView> startMaintenance(@RequestBody AlarmMaintenanceService.CreateRequest body) {
        return Result.ok(maintenance.create(SecurityUtils.currentUser(), access.check(body.nodeId()), body));
    }

    @PostMapping("/maintenance/{id}/end")
    @PreAuthorize("hasAuthority('alarm:manage')")
    public Result<AlarmMaintenanceService.MaintenanceView> endMaintenance(@PathVariable long id) {
        access.check(maintenance.nodeOf(id));
        return Result.ok(maintenance.end(SecurityUtils.currentUser(), id));
    }

    public record AckBody(String comment) {
    }
}
