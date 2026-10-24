package io.github.xxd763795151.fsconsole.call;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.esl.RiskLevel;
import io.github.xxd763795151.fsconsole.esl.parser.JsonParser;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * 实时通话管理。完整 Channel 列表属于较重查询：按需执行、短缓存、请求合并，不在后台持续采集。
 */
@Service
public class CallService {

    private static final Pattern CONTEXT = Pattern.compile("^[A-Za-z0-9_.\\-]{1,64}$");
    /** 常用挂断原因。 */
    public static final Set<String> HANGUP_CAUSES = Set.of("NORMAL_CLEARING", "USER_BUSY", "CALL_REJECTED",
            "NO_ANSWER", "ORIGINATOR_CANCEL", "MANAGER_REQUEST", "NORMAL_TEMPORARY_FAILURE", "SYSTEM_SHUTDOWN");

    private final EslCommandGateway gateway;
    private final NodeConnectionManager connections;
    private final SettingsService settings;
    private final CommandAuthorizer authorizer;

    public CallService(EslCommandGateway gateway, NodeConnectionManager connections, SettingsService settings,
                       CommandAuthorizer authorizer) {
        this.gateway = gateway;
        this.connections = connections;
        this.settings = settings;
        this.authorizer = authorizer;
    }

    public record ChannelQuery(String uuid, String callerNumber, String destination, String state, String keyword,
                               String callId) {
    }

    public record ChannelList(List<ChannelRow> rows, List<NodeError> errors, boolean truncated, Instant fetchedAt) {
    }

    public record NodeError(long nodeId, String nodeName, String message) {
    }

    /** 查询指定范围节点的当前 Channel。离线节点在 errors 中说明，不影响其他节点。 */
    public ChannelList list(List<NodeInfo> nodes, ChannelQuery q, boolean refresh) {
        boolean byCallId = StringUtils.hasText(q.callId());
        if (byCallId) {
            Validators.require(Pattern.compile("^[A-Za-z0-9@._\\-:+]{1,200}$"), q.callId(), "SIP Call-ID");
            if (nodes.size() != 1) {
                throw BizException.badRequest("按 SIP Call-ID 搜索需要查询完整 Channel 变量，请先选择单个节点");
            }
        }
        Duration ttl = settings.seconds(Setting.CACHE_CHANNEL_LIST_SEC);
        String command = byCallId ? "show detailed_channels as json" : "show channels as json";
        List<CompletableFuture<NodeFetch>> futures = new ArrayList<>();
        for (NodeInfo node : nodes) {
            if (!node.enabled()) {
                continue;
            }
            CommandRequest req = CommandRequest.api(node.id(), command).heavy()
                    .cache(byCallId ? Duration.ofSeconds(5) : ttl).refresh(refresh).build();
            futures.add(gateway.execute(req)
                    .handle((r, e) -> e == null ? new NodeFetch(node, r, null) : new NodeFetch(node, null, unwrap(e))));
        }
        List<ChannelRow> rows = new ArrayList<>();
        List<NodeError> errors = new ArrayList<>();
        boolean truncated = false;
        for (CompletableFuture<NodeFetch> f : futures) {
            NodeFetch fetch = f.join();
            if (fetch.error() != null) {
                errors.add(new NodeError(fetch.node().id(), fetch.node().name(), fetch.error()));
                continue;
            }
            CommandResult r = fetch.result();
            if (r.truncated()) {
                truncated = true;
                errors.add(new NodeError(fetch.node().id(), fetch.node().name(), "Channel 数据过大，结果已截断，未能解析"));
                continue;
            }
            if (!r.ok()) {
                errors.add(new NodeError(fetch.node().id(), fetch.node().name(), r.text()));
                continue;
            }
            try {
                for (Map<String, String> raw : JsonParser.rows(r.body())) {
                    if (byCallId && !q.callId().equals(raw.get("variable_sip_call_id"))
                            && !q.callId().equals(raw.get("sip_call_id"))) {
                        continue;
                    }
                    ChannelRow row = toRow(fetch.node(), raw);
                    if (matches(row, q)) {
                        rows.add(row);
                    }
                }
            } catch (IllegalArgumentException e) {
                errors.add(new NodeError(fetch.node().id(), fetch.node().name(), e.getMessage()));
            }
        }
        rows.sort((a, b) -> Long.compare(b.createdEpoch() == null ? 0 : b.createdEpoch(),
                a.createdEpoch() == null ? 0 : a.createdEpoch()));
        return new ChannelList(rows, errors, truncated, Instant.now());
    }

    private record NodeFetch(NodeInfo node, CommandResult result, String error) {
    }

    private static String unwrap(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && (t instanceof java.util.concurrent.CompletionException)) {
            t = t.getCause();
        }
        return t.getMessage();
    }

    private static boolean matches(ChannelRow row, ChannelQuery q) {
        if (StringUtils.hasText(q.uuid()) && !row.uuid().equalsIgnoreCase(q.uuid().trim())
                && !q.uuid().trim().equalsIgnoreCase(row.callUuid())) {
            return false;
        }
        if (StringUtils.hasText(q.callerNumber()) && (row.callerNumber() == null || !row.callerNumber().contains(q.callerNumber().trim()))) {
            return false;
        }
        if (StringUtils.hasText(q.destination()) && (row.destination() == null || !row.destination().contains(q.destination().trim()))) {
            return false;
        }
        if (StringUtils.hasText(q.state()) && !q.state().equalsIgnoreCase(row.state()) && !q.state().equalsIgnoreCase(row.callState())) {
            return false;
        }
        if (StringUtils.hasText(q.keyword())) {
            String kw = q.keyword().trim().toLowerCase(Locale.ROOT);
            return row.fields().values().stream().anyMatch(v -> v != null && v.toLowerCase(Locale.ROOT).contains(kw));
        }
        return true;
    }

    static ChannelRow toRow(NodeInfo node, Map<String, String> f) {
        Long created = parseLong(f.get("created_epoch"));
        Long duration = created == null ? null : Math.max(0, Instant.now().getEpochSecond() - created);
        String name = f.getOrDefault("name", "");
        String profile = null;
        String gw = null;
        String[] parts = name.split("/");
        if (parts.length >= 3 && "sofia".equals(parts[0])) {
            if ("gateway".equals(parts[1]) && parts.length >= 4) {
                gw = parts[2];
            } else {
                profile = parts[1];
            }
        }
        Map<String, String> fields = new LinkedHashMap<>();
        f.forEach((k, v) -> {
            // detailed_channels 含全部变量，列表只保留基础列
            if (!k.startsWith("variable_")) {
                fields.put(k, MaskUtils.isSensitiveKey(k) ? MaskUtils.MASK : v);
            }
        });
        return new ChannelRow(node.id(), node.name(), f.getOrDefault("uuid", ""), f.get("direction"), f.get("state"),
                f.get("callstate"), f.get("cid_num"), f.get("cid_name"), f.get("dest"), f.get("created"), created,
                duration, name, profile, gw, f.get("read_codec"), f.get("write_codec"), f.get("call_uuid"),
                f.get("application"), fields);
    }

    private static Long parseLong(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ detail

    /** 在指定范围节点中定位 UUID（使用轻量的 uuid_exists）。 */
    public List<Long> locate(List<NodeInfo> nodes, String uuid) {
        Validators.uuid(uuid);
        List<CompletableFuture<Long>> futures = new ArrayList<>();
        for (NodeInfo n : nodes) {
            if (!connections.isOnline(n.id())) {
                continue;
            }
            futures.add(gateway.execute(CommandRequest.api(n.id(), "uuid_exists " + uuid).build())
                    .handle((r, e) -> e == null && r.ok() && "true".equalsIgnoreCase(r.text()) ? n.id() : null));
        }
        return futures.stream().map(CompletableFuture::join).filter(java.util.Objects::nonNull).toList();
    }

    public ChannelDetail detail(NodeInfo node, String uuid) {
        Validators.uuid(uuid);
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), "uuid_dump " + uuid + " json").build());
        if (!r.ok()) {
            throw new BizException(HttpStatus.NOT_FOUND, "Channel 不存在或已结束: " + r.text());
        }
        Map<String, String> all;
        try {
            all = JsonParser.flatObject(r.body());
        } catch (IllegalArgumentException e) {
            throw new BizException(HttpStatus.BAD_GATEWAY, e.getMessage());
        }
        Map<String, Object> masked = MaskUtils.maskSensitiveValues(all);
        Map<String, Object> basic = new LinkedHashMap<>();
        Map<String, Object> sip = new LinkedHashMap<>();
        Map<String, Object> rtp = new LinkedHashMap<>();
        Map<String, Object> codec = new LinkedHashMap<>();
        Map<String, Object> variables = new LinkedHashMap<>();
        Map<String, Object> legs = new LinkedHashMap<>();
        masked.forEach((k, v) -> {
            String lk = k.toLowerCase(Locale.ROOT);
            if (k.startsWith("variable_")) {
                variables.put(k.substring("variable_".length()), v);
                if (lk.startsWith("variable_sip_")) {
                    sip.put(k.substring("variable_".length()), v);
                } else if (lk.startsWith("variable_rtp_")) {
                    rtp.put(k.substring("variable_".length()), v);
                }
            } else if (lk.contains("codec")) {
                codec.put(k, v);
            } else if (lk.startsWith("other-leg") || lk.contains("bridge")) {
                legs.put(k, v);
            } else {
                basic.put(k, v);
            }
        });
        for (String key : List.of("bridge_uuid", "signal_bond", "originate_signal_bond", "originator",
                "originatee", "last_bridge_to", "bridge_to", "call_uuid")) {
            Object v = variables.get(key);
            if (v != null && !"".equals(v)) {
                legs.put(key, v);
            }
        }
        Long createdUs = parseLong(all.get("Caller-Channel-Created-Time"));
        Long answeredUs = parseLong(all.get("Caller-Channel-Answered-Time"));
        return new ChannelDetail(node.id(), node.name(), uuid, all.get("Channel-State"), all.get("Channel-Call-State"),
                all.get("Call-Direction"), all.get("Caller-Caller-ID-Number"), all.get("Caller-Caller-ID-Name"),
                all.get("Caller-Destination-Number"), toInstant(createdUs), toInstant(answeredUs),
                all.get("Channel-Read-Codec-Name"), all.get("Channel-Write-Codec-Name"),
                all.get("Other-Leg-Unique-ID"), all.get("variable_bridge_uuid"),
                basic, codec, sip, rtp, legs, variables);
    }

    private static Instant toInstant(Long micros) {
        return micros == null || micros == 0 ? null : Instant.ofEpochMilli(micros / 1000);
    }

    public record ChannelDetail(long nodeId, String nodeName, String uuid, String state, String callState,
                                String direction, String callerNumber, String callerName, String destination,
                                Instant createdAt, Instant answeredAt, String readCodec, String writeCodec,
                                String otherLegUuid, String bridgeUuid, Map<String, Object> basic,
                                Map<String, Object> codec, Map<String, Object> sip, Map<String, Object> rtp,
                                Map<String, Object> legs, Map<String, Object> variables) {
    }

    // ------------------------------------------------------------------ control

    @Audited(value = "CALL_HANGUP", node = "#node.id()", target = "#uuid", detail = "#cause")
    public String hangup(NodeInfo node, String uuid, String cause, boolean confirmed) {
        Validators.uuid(uuid);
        if (StringUtils.hasText(cause) && !HANGUP_CAUSES.contains(cause)) {
            throw BizException.badRequest("不支持的挂断原因");
        }
        String cmd = "uuid_kill " + uuid + (StringUtils.hasText(cause) ? " " + cause : "");
        authorizer.requireConfirmed(confirmed, node.name(), cmd, RiskLevel.CHANGE, "挂断后通话立即结束");
        return change(node, cmd);
    }

    @Audited(value = "CALL_TRANSFER", node = "#node.id()", target = "#uuid")
    public String transfer(NodeInfo node, String uuid, TransferRequest req, boolean confirmed) {
        Validators.uuid(uuid);
        Validators.require(Validators.DESTINATION, req.destination(), "转接目的地");
        String leg = switch (req.leg() == null ? "" : req.leg()) {
            case "" , "aleg" -> "";
            case "bleg" -> "-bleg ";
            case "both" -> "-both ";
            default -> throw BizException.badRequest("leg 仅支持 aleg / bleg / both");
        };
        String dialplan = StringUtils.hasText(req.dialplan()) ? req.dialplan() : "XML";
        if (!"XML".equals(dialplan)) {
            throw BizException.badRequest("仅支持 XML 拨号计划");
        }
        String context = StringUtils.hasText(req.context()) ? req.context() : null;
        if (context != null && !CONTEXT.matcher(context).matches()) {
            throw BizException.badRequest("context 格式不正确");
        }
        String cmd = "uuid_transfer " + uuid + " " + leg + req.destination() + " " + dialplan
                + (context == null ? "" : " " + context);
        authorizer.requireConfirmed(confirmed, node.name(), cmd, RiskLevel.CHANGE, "通话将被转接到新的目的地");
        AuditContext.detail(cmd);
        return change(node, cmd);
    }

    public record TransferRequest(String destination, String leg, String dialplan, String context) {
    }

    @Audited(value = "CALL_HOLD", node = "#node.id()", target = "#uuid", detail = "#hold ? 'hold' : 'unhold'")
    public String hold(NodeInfo node, String uuid, boolean hold, boolean confirmed) {
        Validators.uuid(uuid);
        String cmd = hold ? "uuid_hold " + uuid : "uuid_hold off " + uuid;
        authorizer.requireConfirmed(confirmed, node.name(), cmd, RiskLevel.CHANGE, hold ? "对方将听到保持音" : "恢复通话");
        return change(node, cmd);
    }

    @Audited(value = "CALL_RECORD", node = "#node.id()", target = "#uuid")
    public String record(NodeInfo node, String uuid, boolean start, String fileName, boolean confirmed) {
        Validators.uuid(uuid);
        String dir = settings.string(Setting.CALL_RECORDING_DIR).replaceAll("/+$", "");
        String path;
        if (start) {
            String name = StringUtils.hasText(fileName) ? fileName : uuid + "-" + System.currentTimeMillis() + ".wav";
            Validators.require(Validators.FILE_NAME, name, "录音文件名");
            path = dir + "/" + name;
        } else {
            if (StringUtils.hasText(fileName)) {
                Validators.require(Validators.FILE_NAME, fileName, "录音文件名");
                path = dir + "/" + fileName;
            } else {
                path = "all";
            }
        }
        String cmd = "uuid_record " + uuid + (start ? " start " : " stop ") + path;
        authorizer.requireConfirmed(confirmed, node.name(), cmd, RiskLevel.CHANGE,
                start ? "开始录音（文件保存在 FreeSWITCH 主机，平台不提供下载）" : "停止录音");
        AuditContext.detail(cmd);
        String result = change(node, cmd);
        return start ? path + " " + result : result;
    }

    @Audited(value = "CALL_SETVAR", node = "#node.id()", target = "#uuid", detail = "#name")
    public String setVariable(NodeInfo node, String uuid, String name, String value, boolean confirmed) {
        Validators.uuid(uuid);
        Validators.identifier(name, "变量名");
        List<String> whitelist = settings.list(Setting.CALL_SETVAR_WHITELIST);
        if (!whitelist.contains(name)) {
            throw BizException.forbidden("变量 " + name + " 不在允许修改的范围内（系统设置 → 通话控制）");
        }
        String v = value == null ? "" : value;
        if (!v.isEmpty()) {
            Validators.safeText(v, "变量值", 512);
        }
        String cmd = "uuid_setvar " + uuid + " " + name + (v.isEmpty() ? "" : " " + v);
        authorizer.requireConfirmed(confirmed, node.name(), cmd, RiskLevel.CHANGE, "修改 Channel 变量可能改变后续呼叫流程");
        AuditContext.detail(name + "=" + MaskUtils.truncate(v, 200));
        return change(node, cmd);
    }

    /** 状态变更命令：失败时抛异常（审计记为失败），成功后使相关缓存失效。 */
    private String change(NodeInfo node, String cmd) {
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), cmd).build());
        gateway.invalidate(node.id(), "show channels", "show detailed_channels", "show calls", "uuid_dump");
        if (!r.ok()) {
            throw new BizException(HttpStatus.UNPROCESSABLE_ENTITY, "FreeSWITCH 返回错误: " + r.text());
        }
        AuditContext.result(MaskUtils.truncate(r.text(), 200));
        return r.text();
    }
}
