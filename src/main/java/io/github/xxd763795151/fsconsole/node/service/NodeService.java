package io.github.xxd763795151.fsconsole.node.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.config.CryptoService;
import io.github.xxd763795151.fsconsole.esl.ConnectionTester;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.node.dto.NodeRequest;
import io.github.xxd763795151.fsconsole.node.dto.TestRequest;
import io.github.xxd763795151.fsconsole.node.entity.NodeEntity;
import io.github.xxd763795151.fsconsole.node.entity.NodeGroupRelEntity;
import io.github.xxd763795151.fsconsole.node.entity.NodeTagEntity;
import io.github.xxd763795151.fsconsole.node.entity.NodeTagRelEntity;
import io.github.xxd763795151.fsconsole.node.mapper.NodeGroupRelMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeTagMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeTagRelMapper;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class NodeService {

    private static final Pattern HOST = Pattern.compile(
            "^(?:[A-Za-z0-9](?:[A-Za-z0-9\\-]{0,61}[A-Za-z0-9])?\\.)*[A-Za-z0-9](?:[A-Za-z0-9\\-]{0,61}[A-Za-z0-9])?$"
                    + "|^\\[?[0-9A-Fa-f:.]+]?$");
    private static final Pattern TAG = Pattern.compile("^[\\p{L}\\p{N}_.\\-]{1,32}$");

    private final NodeMapper nodeMapper;
    private final NodeGroupRelMapper groupRelMapper;
    private final NodeTagMapper tagMapper;
    private final NodeTagRelMapper tagRelMapper;
    private final NodeDirectory directory;
    private final CryptoService crypto;
    private final SettingsService settings;
    private final ApplicationEventPublisher publisher;
    private final ConnectionTester tester;
    private final AuditService auditService;

    public NodeService(NodeMapper nodeMapper, NodeGroupRelMapper groupRelMapper, NodeTagMapper tagMapper,
                       NodeTagRelMapper tagRelMapper, NodeDirectory directory, CryptoService crypto,
                       SettingsService settings, ApplicationEventPublisher publisher, ConnectionTester tester,
                       AuditService auditService) {
        this.nodeMapper = nodeMapper;
        this.groupRelMapper = groupRelMapper;
        this.tagMapper = tagMapper;
        this.tagRelMapper = tagRelMapper;
        this.directory = directory;
        this.crypto = crypto;
        this.settings = settings;
        this.publisher = publisher;
        this.tester = tester;
        this.auditService = auditService;
    }

    /** 解密后的 ESL 密码，仅供 ESL 连接层使用。 */
    public String eslPassword(long nodeId) {
        NodeEntity node = nodeMapper.selectById(nodeId);
        if (node == null) {
            throw BizException.notFound("节点不存在");
        }
        return crypto.decrypt(node.getPasswordEnc());
    }

    /**
     * 连接测试，结果写入审计。传 nodeId 且未填写密码时使用已保存的密码（密码不回传前端）。
     */
    public ConnectionTester.TestResult testConnection(TestRequest req) {
        String password = req.password();
        if ((password == null || password.isEmpty()) && req.nodeId() != null) {
            password = eslPassword(req.nodeId());
        }
        if (password == null || password.isEmpty()) {
            throw BizException.badRequest("请填写 ESL 密码");
        }
        if (req.host() == null || req.host().isBlank()) {
            throw BizException.badRequest("请填写主机地址");
        }
        int port = req.port() == null ? 8021 : req.port();
        if (port < 1 || port > 65535) {
            throw BizException.badRequest("ESL 端口范围为 1-65535");
        }
        String host = req.host().trim();
        int connectTimeout = clamp(req.connectTimeoutMs(), 5000, 500, 60_000);
        int commandTimeout = clamp(req.commandTimeoutMs(), 15_000, 1000, 120_000);
        long start = System.currentTimeMillis();
        ConnectionTester.TestResult result = tester.test(host, port, password,
                Duration.ofMillis(connectTimeout), Duration.ofMillis(commandTimeout));
        auditService.record("NODE_TEST", req.nodeId(), host + ":" + port, null, result.success(),
                result.success() ? "连接测试成功" : result.steps().getLast().message(), System.currentTimeMillis() - start);
        return result;
    }

    private static int clamp(Integer value, int def, int min, int max) {
        if (value == null) {
            return def;
        }
        return Math.max(min, Math.min(max, value));
    }

    @Transactional
    @Audited(value = "NODE_CREATE", target = "#req.name()")
    public long create(NodeRequest req) {
        validate(req, true);
        ensureUniqueName(req.name(), null);
        NodeEntity node = new NodeEntity();
        apply(node, req);
        node.setPasswordEnc(crypto.encrypt(req.password()));
        node.setCreatedAt(LocalDateTime.now());
        node.setUpdatedAt(LocalDateTime.now());
        nodeMapper.insert(node);
        saveRelations(node.getId(), req);
        directory.reload();
        AuditContext.nodeId(node.getId());
        AuditContext.detail(describe(req));
        publisher.publishEvent(new NodeChangedEvent(node.getId(), NodeChangedEvent.Kind.CREATED, true));
        return node.getId();
    }

    @Transactional
    @Audited(value = "NODE_UPDATE", node = "#id", target = "#req.name()")
    public void update(long id, NodeRequest req) {
        NodeEntity node = nodeMapper.selectById(id);
        if (node == null) {
            throw BizException.notFound("节点不存在");
        }
        validate(req, false);
        ensureUniqueName(req.name(), id);
        boolean connectionChanged = !Objects.equals(node.getHost(), req.host().trim())
                || !Objects.equals(node.getPort(), portOf(req))
                || !Objects.equals(node.getEnabled(), req.enabled() == null || req.enabled())
                || !Objects.equals(node.getConnectTimeoutMs(), connectTimeoutOf(req))
                || !Objects.equals(node.getCommandTimeoutMs(), commandTimeoutOf(req))
                || req.password() != null && !req.password().isEmpty();
        apply(node, req);
        if (req.password() != null && !req.password().isEmpty()) {
            node.setPasswordEnc(crypto.encrypt(req.password()));
        }
        node.setUpdatedAt(LocalDateTime.now());
        nodeMapper.updateById(node);
        groupRelMapper.delete(Wrappers.<NodeGroupRelEntity>lambdaQuery().eq(NodeGroupRelEntity::getNodeId, id));
        tagRelMapper.delete(Wrappers.<NodeTagRelEntity>lambdaQuery().eq(NodeTagRelEntity::getNodeId, id));
        saveRelations(id, req);
        directory.reload();
        AuditContext.detail(describe(req) + (connectionChanged ? "，连接参数已变更" : ""));
        publisher.publishEvent(new NodeChangedEvent(id, NodeChangedEvent.Kind.UPDATED, connectionChanged));
    }

    @Transactional
    @Audited(value = "NODE_DELETE", node = "#id")
    public void delete(long id) {
        NodeEntity node = nodeMapper.selectById(id);
        if (node == null) {
            throw BizException.notFound("节点不存在");
        }
        AuditContext.target(node.getName());
        AuditContext.detail(node.getHost() + ":" + node.getPort());
        groupRelMapper.delete(Wrappers.<NodeGroupRelEntity>lambdaQuery().eq(NodeGroupRelEntity::getNodeId, id));
        tagRelMapper.delete(Wrappers.<NodeTagRelEntity>lambdaQuery().eq(NodeTagRelEntity::getNodeId, id));
        nodeMapper.deleteById(id);
        directory.reload();
        // 审计记录与命令历史保留（其中冗余了节点名称）
        publisher.publishEvent(new NodeChangedEvent(id, NodeChangedEvent.Kind.DELETED, true));
    }

    public List<NodeTagEntity> tags() {
        return tagMapper.selectList(Wrappers.<NodeTagEntity>lambdaQuery().orderByAsc(NodeTagEntity::getName));
    }

    private void validate(NodeRequest req, boolean creating) {
        if (req.name() == null || req.name().isBlank() || req.name().length() > 64) {
            throw BizException.badRequest("节点名称不能为空且不超过 64 个字符");
        }
        if (req.host() == null || !HOST.matcher(req.host().trim()).matches() || req.host().length() > 255) {
            throw BizException.badRequest("主机地址格式不正确");
        }
        int port = portOf(req);
        if (port < 1 || port > 65535) {
            throw BizException.badRequest("ESL 端口范围为 1-65535");
        }
        if (creating && (req.password() == null || req.password().isEmpty())) {
            throw BizException.badRequest("ESL 密码不能为空");
        }
        if (req.password() != null && (req.password().length() > 128 || req.password().indexOf('\n') >= 0
                || req.password().indexOf('\r') >= 0)) {
            throw BizException.badRequest("ESL 密码格式不正确");
        }
        int connectTimeout = connectTimeoutOf(req);
        int commandTimeout = commandTimeoutOf(req);
        if (connectTimeout < 500 || connectTimeout > 60_000) {
            throw BizException.badRequest("连接超时范围为 500-60000 毫秒");
        }
        if (commandTimeout < 1000 || commandTimeout > 120_000) {
            throw BizException.badRequest("命令超时范围为 1000-120000 毫秒");
        }
        if (req.description() != null && req.description().length() > 255) {
            throw BizException.badRequest("节点描述不超过 255 个字符");
        }
        if (req.tags() != null) {
            for (String tag : req.tags()) {
                if (tag == null || !TAG.matcher(tag).matches()) {
                    throw BizException.badRequest("标签只能包含文字、数字、下划线、点和短横线，长度 1-32");
                }
            }
        }
        if (req.groupIds() != null) {
            for (Long groupId : req.groupIds()) {
                if (directory.group(groupId).isEmpty()) {
                    throw BizException.badRequest("节点分组不存在: " + groupId);
                }
            }
        }
    }

    private void ensureUniqueName(String name, Long excludeId) {
        long count = nodeMapper.selectCount(Wrappers.<NodeEntity>lambdaQuery()
                .eq(NodeEntity::getName, name.trim()).ne(excludeId != null, NodeEntity::getId, excludeId));
        if (count > 0) {
            throw BizException.conflict("节点名称已存在");
        }
    }

    private void apply(NodeEntity node, NodeRequest req) {
        node.setName(req.name().trim());
        node.setDescription(req.description());
        node.setHost(req.host().trim());
        node.setPort(portOf(req));
        node.setEnabled(req.enabled() == null || req.enabled());
        node.setConnectTimeoutMs(connectTimeoutOf(req));
        node.setCommandTimeoutMs(commandTimeoutOf(req));
    }

    private void saveRelations(long nodeId, NodeRequest req) {
        if (req.groupIds() != null) {
            req.groupIds().stream().distinct().forEach(g -> groupRelMapper.insert(new NodeGroupRelEntity(nodeId, g)));
        }
        if (req.tags() != null) {
            for (String name : req.tags().stream().map(String::trim).distinct().toList()) {
                NodeTagEntity tag = tagMapper.selectOne(Wrappers.<NodeTagEntity>lambdaQuery().eq(NodeTagEntity::getName, name));
                if (tag == null) {
                    tag = new NodeTagEntity();
                    tag.setName(name);
                    tagMapper.insert(tag);
                }
                tagRelMapper.insert(new NodeTagRelEntity(nodeId, tag.getId()));
            }
        }
    }

    private static int portOf(NodeRequest req) {
        return req.port() == null ? 8021 : req.port();
    }

    private int connectTimeoutOf(NodeRequest req) {
        return req.connectTimeoutMs() == null ? settings.intValue(Setting.ESL_DEFAULT_CONNECT_TIMEOUT_MS) : req.connectTimeoutMs();
    }

    private int commandTimeoutOf(NodeRequest req) {
        return req.commandTimeoutMs() == null ? settings.intValue(Setting.ESL_DEFAULT_COMMAND_TIMEOUT_MS) : req.commandTimeoutMs();
    }

    private static String describe(NodeRequest req) {
        return "host=" + req.host() + ", port=" + (req.port() == null ? 8021 : req.port())
                + ", enabled=" + (req.enabled() == null || req.enabled()) + ", groups=" + req.groupIds()
                + ", tags=" + req.tags();
    }
}
