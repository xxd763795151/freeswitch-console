package io.github.xxd763795151.fsconsole.collector;

import io.github.xxd763795151.esl.event.EslEvent;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.esl.NodeEventListener;
import io.github.xxd763795151.fsconsole.esl.NodeStateChangedEvent;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;
import io.github.xxd763795151.fsconsole.esl.parser.StatusParser;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 全部节点的运行态缓存。工作台、节点列表等页面只读这里，多用户访问不会重复查询 FreeSWITCH。
 */
@Component
public class NodeRuntimeCache implements NodeEventListener {

    private static final int MAX_GATEWAY_EVENTS = 200;
    private static final int MAX_KNOWN_PROFILES = 200;

    private final Map<Long, NodeRuntime> runtimes = new ConcurrentHashMap<>();
    private final NodeConnectionManager connections;
    private final EslCommandGateway gateway;
    private volatile java.util.function.LongConsumer resyncRequester;

    public NodeRuntimeCache(NodeConnectionManager connections, EslCommandGateway gateway) {
        this.connections = connections;
        this.gateway = gateway;
    }

    /** 由采集调度器注册：网关状态变化或事件丢失后请求补采。 */
    void onResyncRequest(java.util.function.LongConsumer requester) {
        this.resyncRequester = requester;
    }

    NodeRuntime runtime(long nodeId) {
        return runtimes.computeIfAbsent(nodeId, NodeRuntime::new);
    }

    public RuntimeSnapshot snapshot(long nodeId) {
        NodeRuntime r = runtime(nodeId);
        List<Map<String, String>> gws = r.gateways;
        int total = gws == null ? 0 : gws.size();
        int abnormal = gws == null ? 0 : (int) gws.stream().filter(GatewayHealth::abnormal).count();
        Map<String, RuntimeSnapshot.CollectView> collect = new LinkedHashMap<>();
        r.collect.forEach((task, s) -> collect.put(task, new RuntimeSnapshot.CollectView(s.consecutiveFailures,
                s.lastError, s.lastErrorAt, s.lastSuccessAt, s.lastDurationMs)));
        Set<String> modules = r.modules;
        return new RuntimeSnapshot(nodeId, connections.info(nodeId), r.version, r.status, r.statusAt, r.channels,
                r.calls, r.countsAt, SofiaParser.withGatewayCounts(r.profiles, gws), r.profilesAt, total, abnormal, r.gatewaysAt, r.sofiaAvailable,
                modules == null ? null : modules.stream().sorted().toList(), r.dataIncomplete,
                gateway.stats(nodeId), collect);
    }

    public List<Map<String, String>> gateways(long nodeId) {
        List<Map<String, String>> g = runtime(nodeId).gateways;
        return g == null ? List.of() : g;
    }

    public Instant gatewaysAt(long nodeId) {
        return runtime(nodeId).gatewaysAt;
    }

    public List<ProfileSummary> profiles(long nodeId) {
        NodeRuntime r = runtime(nodeId);
        List<ProfileSummary> p = r.profiles;
        return p == null ? List.of() : SofiaParser.withGatewayCounts(p, r.gateways);
    }

    public Boolean sofiaAvailable(long nodeId) {
        return runtime(nodeId).sofiaAvailable;
    }

    // ------------------------------------------------------------------ updates from collector

    void updateStatus(long nodeId, StatusInfo status) {
        NodeRuntime r = runtime(nodeId);
        r.status = status;
        r.statusAt = Instant.now();
        if (status != null && status.version() != null && r.version == null) {
            r.version = status.version();
        }
    }

    void updateCounts(long nodeId, Integer channels, Integer calls) {
        NodeRuntime r = runtime(nodeId);
        r.channels = channels;
        r.calls = calls;
        r.countsAt = Instant.now();
    }

    public void updateProfiles(long nodeId, List<ProfileSummary> profiles) {
        NodeRuntime r = runtime(nodeId);
        r.profiles = List.copyOf(profiles);
        r.profilesAt = Instant.now();
        profiles.forEach(p -> {
            if (r.knownProfiles.size() < MAX_KNOWN_PROFILES) {
                r.knownProfiles.add(p.name());
            }
        });
    }

    /** 曾经运行过的 Profile 名称（含当前未运行的）。 */
    public List<String> knownProfiles(long nodeId) {
        return runtime(nodeId).knownProfiles.stream().sorted().toList();
    }

    /** 最近的网关状态变化事件（新的在前）；gatewayName 为空时返回全部。 */
    public List<GatewayStateEvent> gatewayEvents(long nodeId, String gatewayName) {
        NodeRuntime r = runtime(nodeId);
        List<GatewayStateEvent> list;
        synchronized (r.gatewayEvents) {
            list = new ArrayList<>(r.gatewayEvents);
        }
        java.util.Collections.reverse(list);
        return gatewayName == null ? list : list.stream().filter(e -> gatewayName.equals(e.gateway())).toList();
    }

    /** 已加载模块提供的 API 命令名；null 表示尚未探测或探测失败。 */
    public Set<String> apiNames(long nodeId) {
        return runtime(nodeId).apiNames;
    }

    public Instant capabilitiesAt(long nodeId) {
        return runtime(nodeId).capabilitiesAt;
    }

    public void updateGateways(long nodeId, List<Map<String, String>> gateways) {
        NodeRuntime r = runtime(nodeId);
        r.gateways = List.copyOf(gateways);
        r.gatewaysAt = Instant.now();
        r.dataIncomplete = false;
    }

    void updateCapabilities(long nodeId, String version, Set<String> modules, Set<String> apiNames) {
        NodeRuntime r = runtime(nodeId);
        if (version != null) {
            r.version = version;
        }
        if (modules != null) {
            r.modules = Set.copyOf(modules);
            r.sofiaAvailable = modules.contains("mod_sofia");
        }
        if (apiNames != null) {
            r.apiNames = Set.copyOf(apiNames);
        }
        r.capabilitiesAt = Instant.now();
    }

    void markSofiaUnavailable(long nodeId) {
        runtime(nodeId).sofiaAvailable = false;
    }

    void recordCollect(long nodeId, String task, boolean success, String error, long durationMs) {
        NodeRuntime.CollectState s = runtime(nodeId).collect.computeIfAbsent(task, k -> new NodeRuntime.CollectState());
        s.lastDurationMs = durationMs;
        if (success) {
            s.consecutiveFailures = 0;
            s.lastSuccessAt = Instant.now();
        } else {
            s.consecutiveFailures++;
            s.lastError = error;
            s.lastErrorAt = Instant.now();
        }
    }

    // ------------------------------------------------------------------ events

    @Override
    public void onNodeEvent(long nodeId, EslEvent event) {
        if ("HEARTBEAT".equals(event.name())) {
            NodeRuntime r = runtime(nodeId);
            StatusInfo hb = StatusParser.fromHeartbeat(event);
            StatusInfo prev = r.status;
            Integer spsMax = prev == null ? null : prev.spsMax();
            r.status = new StatusInfo(hb.uptimeSeconds(), hb.version() != null ? hb.version() : prev == null ? null : prev.version(),
                    hb.ready(), hb.sessionsSinceStartup(), hb.sessions(), hb.sessionsPeak(), hb.sessionsPeak5min(),
                    hb.sps(), spsMax, hb.spsPeak(), hb.spsPeak5min(), hb.maxSessions(), hb.idleCpu());
            r.statusAt = Instant.now();
        } else if (event.isCustom() && "sofia::gateway_state".equals(event.subclass())) {
            onGatewayState(nodeId, event);
        }
    }

    private void onGatewayState(long nodeId, EslEvent event) {
        String name = event.header("Gateway");
        String state = event.header("State");
        // 事件头 Ping-Status 才是网关 UP/DOWN 状态；Status 是最近一次注册请求的 SIP 响应码，不能写入网关 status
        String pingStatus = event.header("Ping-Status");
        NodeRuntime r = runtime(nodeId);
        if (name != null) {
            synchronized (r.gatewayEvents) {
                r.gatewayEvents.addLast(new GatewayStateEvent(Instant.now(), name, state, pingStatus,
                        event.header("Status"), event.header("Phrase")));
                while (r.gatewayEvents.size() > MAX_GATEWAY_EVENTS) {
                    r.gatewayEvents.pollFirst();
                }
            }
        }
        List<Map<String, String>> current = r.gateways;
        if (name != null && state != null && current != null) {
            List<Map<String, String>> updated = new ArrayList<>(current.size());
            for (Map<String, String> g : current) {
                if (name.equals(g.get("name"))) {
                    Map<String, String> copy = new LinkedHashMap<>(g);
                    copy.put("state", state);
                    if (pingStatus != null) {
                        copy.put("status", pingStatus);
                    }
                    updated.add(copy);
                } else {
                    updated.add(g);
                }
            }
            r.gateways = List.copyOf(updated);
        }
        gateway.invalidate(nodeId, "sofia xmlstatus gateway", "sofia xmlstatus");
        java.util.function.LongConsumer requester = resyncRequester;
        if (requester != null) {
            requester.accept(nodeId);
        }
    }

    @Override
    public void onEventsDropped(long nodeId) {
        runtime(nodeId).dataIncomplete = true;
        java.util.function.LongConsumer requester = resyncRequester;
        if (requester != null) {
            requester.accept(nodeId);
        }
    }

    @EventListener
    public void onNodeState(NodeStateChangedEvent event) {
        if (event.to().isOnline() || event.from() != null && event.from().isOnline()) {
            runtime(event.nodeId()).reset();
        }
    }

    @EventListener
    public void onNodeChanged(NodeChangedEvent event) {
        if (event.kind() == NodeChangedEvent.Kind.DELETED) {
            runtimes.remove(event.nodeId());
        }
    }
}
