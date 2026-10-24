package io.github.xxd763795151.fsconsole.module;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.parser.ModuleParser;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * 模块查询：经调度中心执行 show modules（重型命令，带缓存与请求合并）并解析结果。
 */
@Service
public class ModuleService {

    private final EslCommandGateway gateway;
    private final SettingsService settings;

    public ModuleService(EslCommandGateway gateway, SettingsService settings) {
        this.gateway = gateway;
        this.settings = settings;
    }

    public record ModuleList(long nodeId, String nodeName, List<ModuleParser.ModuleInfo> modules, Instant fetchedAt,
                             boolean cached) {
    }

    public ModuleList list(NodeInfo node, boolean refresh) {
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), "show modules as json").heavy()
                .cache(settings.seconds(Setting.CACHE_MODULE_SEC)).refresh(refresh).build());
        if (!r.ok()) {
            throw new BizException(HttpStatus.BAD_GATEWAY, "查询模块失败: " + r.text());
        }
        try {
            return new ModuleList(node.id(), node.name(), ModuleParser.parse(r.body()), r.executedAt(), r.cached());
        } catch (IllegalArgumentException e) {
            throw new BizException(HttpStatus.BAD_GATEWAY, e.getMessage());
        }
    }
}
