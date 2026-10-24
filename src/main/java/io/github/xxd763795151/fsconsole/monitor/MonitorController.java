package io.github.xxd763795151.fsconsole.monitor;

import io.github.xxd763795151.fsconsole.collector.MetricWriter;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.collector.RuntimeSnapshot;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/monitor")
@PreAuthorize("hasAuthority('monitor:view')")
public class MonitorController {

    private final MonitorService monitorService;
    private final NodeAccessService access;
    private final NodeRuntimeCache runtimeCache;
    private final MetricWriter metricWriter;

    public MonitorController(MonitorService monitorService, NodeAccessService access, NodeRuntimeCache runtimeCache,
                             MetricWriter metricWriter) {
        this.monitorService = monitorService;
        this.access = access;
        this.runtimeCache = runtimeCache;
        this.metricWriter = metricWriter;
    }

    /** 各节点当前指标（来自运行态缓存）。 */
    @GetMapping("/current")
    public Result<List<NodeMetric>> current(@RequestParam(required = false) Long nodeId,
                                            @RequestParam(required = false) Long groupId) {
        return Result.ok(access.resolveScope(nodeId, groupId).stream()
                .map(n -> new NodeMetric(n.id(), n.name(), runtimeCache.snapshot(n.id())))
                .toList());
    }

    @GetMapping("/trend")
    public Result<MonitorService.Trend> trend(@RequestParam(required = false) Long nodeId,
                                              @RequestParam(required = false) Long groupId,
                                              @RequestParam(defaultValue = "1h") String range) {
        List<NodeInfo> nodes = access.resolveScope(nodeId, groupId);
        return Result.ok(monitorService.trend(nodes, MonitorService.Range.parse(range)));
    }

    /** 平台自身状态：监控写入队列。 */
    @GetMapping("/platform")
    public Result<MetricWriter.WriterStats> platform() {
        return Result.ok(metricWriter.stats());
    }

    public record NodeMetric(long nodeId, String nodeName, RuntimeSnapshot runtime) {
    }
}
