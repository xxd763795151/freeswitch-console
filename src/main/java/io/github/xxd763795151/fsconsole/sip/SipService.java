package io.github.xxd763795151.fsconsole.sip;

import io.github.xxd763795151.fsconsole.collector.GatewayHealth;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.Registration;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Sofia Profile / Gateway / 注册查询。Profile 与网关列表优先读取后台低频采集的缓存，
 * 用户手动刷新时经调度中心查询（带缓存与请求合并）；注册信息只按需查询。
 */
@Service
public class SipService {

    private final EslCommandGateway gateway;
    private final NodeRuntimeCache runtimeCache;
    private final SettingsService settings;

    public SipService(EslCommandGateway gateway, NodeRuntimeCache runtimeCache, SettingsService settings) {
        this.gateway = gateway;
        this.runtimeCache = runtimeCache;
        this.settings = settings;
    }

    public record NodeError(long nodeId, String nodeName, String message) {
    }

    public record ProfileRow(long nodeId, String nodeName, ProfileSummary profile, Instant updatedAt) {
    }

    public record ProfileList(List<ProfileRow> rows, List<NodeError> errors) {
    }

    public record GatewayRow(long nodeId, String nodeName, String profile, String name, String state, String status,
                             boolean abnormal, Map<String, String> fields, Instant updatedAt) {
    }

    public record GatewayList(List<GatewayRow> rows, List<NodeError> errors) {
    }

    // ------------------------------------------------------------------ profiles

    public ProfileList profiles(List<NodeInfo> nodes, boolean refresh) {
        List<ProfileRow> rows = new ArrayList<>();
        List<NodeError> errors = new ArrayList<>();
        List<CompletableFuture<Void>> pending = new ArrayList<>();
        for (NodeInfo node : nodes) {
            if (!node.enabled()) {
                continue;
            }
            List<ProfileSummary> cached = runtimeCache.profiles(node.id());
            Instant at = runtimeCache.snapshot(node.id()).profilesAt();
            if (!refresh && at != null) {
                cached.forEach(p -> rows.add(new ProfileRow(node.id(), node.name(), p, at)));
                continue;
            }
            CommandRequest req = CommandRequest.api(node.id(), "sofia xmlstatus").heavy()
                    .cache(settings.seconds(Setting.CACHE_SOFIA_SEC)).refresh(refresh).build();
            pending.add(gateway.execute(req).handle((r, e) -> {
                synchronized (rows) {
                    if (e != null) {
                        errors.add(new NodeError(node.id(), node.name(), cause(e)));
                    } else if (!r.ok()) {
                        errors.add(new NodeError(node.id(), node.name(), "Sofia 不可用: " + r.text()));
                    } else {
                        try {
                            SofiaParser.withGatewayCounts(SofiaParser.profiles(r.body()), runtimeCache.gateways(node.id()))
                                    .forEach(p -> rows.add(new ProfileRow(node.id(), node.name(), p, r.executedAt())));
                        } catch (IllegalArgumentException ex) {
                            errors.add(new NodeError(node.id(), node.name(), ex.getMessage()));
                        }
                    }
                }
                return null;
            }));
        }
        pending.forEach(CompletableFuture::join);
        rows.sort((a, b) -> a.nodeId() != b.nodeId() ? Long.compare(a.nodeId(), b.nodeId())
                : a.profile().name().compareTo(b.profile().name()));
        return new ProfileList(rows, errors);
    }

    public Map<String, String> profileDetail(NodeInfo node, String profile) {
        Validators.identifier(profile, "Profile");
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), "sofia xmlstatus profile " + profile)
                .cache(settings.seconds(Setting.CACHE_SOFIA_SEC)).build());
        if (!r.ok() || r.text().startsWith("Invalid")) {
            throw new BizException(HttpStatus.NOT_FOUND, "Profile 不存在: " + r.text());
        }
        try {
            return SofiaParser.profileInfo(r.body());
        } catch (IllegalArgumentException e) {
            throw new BizException(HttpStatus.NOT_FOUND, "Profile 不存在或无法解析: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ gateways

    public GatewayList gateways(List<NodeInfo> nodes, String profile, boolean refresh) {
        List<GatewayRow> rows = new ArrayList<>();
        List<NodeError> errors = new ArrayList<>();
        List<CompletableFuture<Void>> pending = new ArrayList<>();
        for (NodeInfo node : nodes) {
            if (!node.enabled()) {
                continue;
            }
            Instant at = runtimeCache.gatewaysAt(node.id());
            if (!refresh && at != null) {
                runtimeCache.gateways(node.id()).forEach(g -> rows.add(toRow(node, g, at)));
                continue;
            }
            CommandRequest req = CommandRequest.api(node.id(), "sofia xmlstatus gateway").heavy()
                    .cache(settings.seconds(Setting.CACHE_GATEWAY_SEC)).refresh(refresh).build();
            pending.add(gateway.execute(req).handle((r, e) -> {
                synchronized (rows) {
                    if (e != null) {
                        errors.add(new NodeError(node.id(), node.name(), cause(e)));
                    } else if (!r.ok()) {
                        errors.add(new NodeError(node.id(), node.name(), "Sofia 不可用: " + r.text()));
                    } else {
                        try {
                            List<Map<String, String>> list = SofiaParser.gateways(r.body());
                            runtimeCache.updateGateways(node.id(), list);
                            list.forEach(g -> rows.add(toRow(node, g, r.executedAt())));
                        } catch (IllegalArgumentException ex) {
                            errors.add(new NodeError(node.id(), node.name(), ex.getMessage()));
                        }
                    }
                }
                return null;
            }));
        }
        pending.forEach(CompletableFuture::join);
        List<GatewayRow> filtered = rows.stream()
                .filter(g -> !StringUtils.hasText(profile) || profile.equals(g.profile()))
                .sorted((a, b) -> a.nodeId() != b.nodeId() ? Long.compare(a.nodeId(), b.nodeId())
                        : (a.profile() + a.name()).compareTo(b.profile() + b.name()))
                .toList();
        return new GatewayList(filtered, errors);
    }

    private static GatewayRow toRow(NodeInfo node, Map<String, String> g, Instant at) {
        return new GatewayRow(node.id(), node.name(), g.get("profile"), g.get("name"), g.get("state"), g.get("status"),
                GatewayHealth.abnormal(g), g, at);
    }

    /** 网关详情。按 节点 + Profile + 名称 定位，避免不同 Profile 下同名网关产生歧义。 */
    public GatewayRow gatewayDetail(NodeInfo node, String profile, String name) {
        Validators.identifier(name, "网关名称");
        if (StringUtils.hasText(profile)) {
            Validators.identifier(profile, "Profile");
        }
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), "sofia xmlstatus gateway " + name)
                .cache(settings.seconds(Setting.CACHE_GATEWAY_SEC)).build());
        if (!r.ok() || r.text().startsWith("Invalid")) {
            throw new BizException(HttpStatus.NOT_FOUND, "网关不存在: " + r.text());
        }
        List<Map<String, String>> list;
        try {
            list = SofiaParser.gateways(r.body());
        } catch (IllegalArgumentException e) {
            throw new BizException(HttpStatus.NOT_FOUND, "网关不存在或无法解析: " + e.getMessage());
        }
        Map<String, String> g = list.stream()
                .filter(x -> !StringUtils.hasText(profile) || profile.equals(x.get("profile")))
                .findFirst()
                .orElseThrow(() -> BizException.notFound("Profile " + profile + " 下不存在网关 " + name));
        return toRow(node, g, r.executedAt());
    }

    // ------------------------------------------------------------------ registrations

    public record RegistrationRow(long nodeId, String nodeName, Registration registration) {
    }

    public record RegistrationList(List<RegistrationRow> rows, List<NodeError> errors, boolean truncated) {
    }

    /**
     * 注册查询（按需）。search 非空时交由 FreeSWITCH 过滤（sofia xmlstatus profile P reg SEARCH），减少返回数据。
     */
    public RegistrationList registrations(List<NodeInfo> nodes, String profile, String search, String domain,
                                          String contact, boolean refresh) {
        if (StringUtils.hasText(profile)) {
            Validators.identifier(profile, "Profile");
        }
        if (StringUtils.hasText(search)) {
            Validators.require(Validators.SIP_TOKEN, search, "用户");
        }
        List<RegistrationRow> rows = new ArrayList<>();
        List<NodeError> errors = new ArrayList<>();
        boolean truncated = false;
        for (NodeInfo node : nodes) {
            if (!node.enabled()) {
                continue;
            }
            List<String> profiles;
            if (StringUtils.hasText(profile)) {
                profiles = List.of(profile);
            } else {
                profiles = runtimeCache.profiles(node.id()).stream().map(ProfileSummary::name).toList();
                if (profiles.isEmpty()) {
                    errors.add(new NodeError(node.id(), node.name(), "尚未获取到 Profile 列表（节点离线或 Sofia 不可用）"));
                    continue;
                }
            }
            List<CompletableFuture<CommandResult>> futures = new ArrayList<>();
            for (String p : profiles) {
                String cmd = "sofia xmlstatus profile " + p + " reg" + (StringUtils.hasText(search) ? " " + search : "");
                futures.add(gateway.execute(CommandRequest.api(node.id(), cmd).heavy()
                        .cache(settings.seconds(Setting.CACHE_REGISTRATION_SEC)).refresh(refresh).build()));
            }
            for (int i = 0; i < futures.size(); i++) {
                String p = profiles.get(i);
                try {
                    CommandResult r = futures.get(i).join();
                    if (r.truncated()) {
                        truncated = true;
                    }
                    if (!r.ok()) {
                        errors.add(new NodeError(node.id(), node.name(), p + ": " + r.text()));
                        continue;
                    }
                    for (Registration reg : SofiaParser.registrations(p, r.body())) {
                        if (matches(reg, domain, contact)) {
                            rows.add(new RegistrationRow(node.id(), node.name(), reg));
                        }
                    }
                } catch (RuntimeException e) {
                    errors.add(new NodeError(node.id(), node.name(), p + ": " + cause(e)));
                }
            }
        }
        return new RegistrationList(rows, errors, truncated);
    }

    private static boolean matches(Registration reg, String domain, String contact) {
        if (StringUtils.hasText(domain)) {
            String d = domain.toLowerCase(Locale.ROOT);
            String user = reg.user() == null ? "" : reg.user().toLowerCase(Locale.ROOT);
            String realm = reg.sipAuthRealm() == null ? "" : reg.sipAuthRealm().toLowerCase(Locale.ROOT);
            if (!user.endsWith("@" + d) && !realm.equals(d)) {
                return false;
            }
        }
        if (StringUtils.hasText(contact)) {
            return reg.contact() != null && reg.contact().toLowerCase(Locale.ROOT).contains(contact.toLowerCase(Locale.ROOT));
        }
        return true;
    }

    private static String cause(Throwable e) {
        Throwable t = e;
        while (t instanceof java.util.concurrent.CompletionException && t.getCause() != null) {
            t = t.getCause();
        }
        return t.getMessage();
    }
}
