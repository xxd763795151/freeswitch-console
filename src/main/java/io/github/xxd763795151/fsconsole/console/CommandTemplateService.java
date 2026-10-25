package io.github.xxd763795151.fsconsole.console;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.console.CommandCatalog.Param;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRisk;
import io.github.xxd763795151.fsconsole.esl.RiskLevel;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 可管理的命令模板。模板只是带参数的命令文本：保存时校验定义并拒绝预估为“禁止执行”的命令；
 * 执行时按实际渲染结果走与原始命令完全相同的授权（{@link ConsoleService#execute}），
 * 因此模板不能放宽任何权限或风险控制。内置命令库仍由 {@link CommandCatalog} 提供。
 */
@Service
public class CommandTemplateService {

    private static final TypeReference<List<Param>> PARAMS = new TypeReference<>() {
    };

    private final CommandTemplateMapper mapper;
    private final ConsoleService consoleService;
    private final CommandAuthorizer authorizer;
    private final JsonMapper json;

    public CommandTemplateService(CommandTemplateMapper mapper, ConsoleService consoleService,
                                  CommandAuthorizer authorizer, JsonMapper json) {
        this.mapper = mapper;
        this.consoleService = consoleService;
        this.authorizer = authorizer;
        this.json = json;
    }

    /**
     * @param risk       按样例参数预估的风险等级（实际以执行时渲染出的命令为准）
     * @param riskReason 预估风险说明
     */
    public record TemplateView(long id, String name, String category, String description, String template,
                               List<Param> params, String example, boolean bgapiSuggested, boolean enabled,
                               RiskLevel risk, String riskReason, String createdByName, LocalDateTime createdAt,
                               String updatedByName, LocalDateTime updatedAt) {
    }

    public record TemplateRequest(String name, String category, String description, String template,
                                  List<Param> params, String example, Boolean bgapiSuggested, Boolean enabled) {
    }

    public record Preview(String command, RiskLevel risk, String reason, List<String> permissions) {
    }

    public List<TemplateView> list(boolean includeDisabled) {
        return mapper.selectList(Wrappers.<CommandTemplateEntity>lambdaQuery()
                        .eq(!includeDisabled, CommandTemplateEntity::getEnabled, true)
                        .orderByAsc(CommandTemplateEntity::getCategory)
                        .orderByAsc(CommandTemplateEntity::getName))
                .stream().map(this::view).toList();
    }

    public TemplateView get(long id) {
        return view(load(id));
    }

    @Audited(value = "COMMAND_TEMPLATE_CREATE", target = "#req.name()")
    public TemplateView create(LoginUser user, TemplateRequest req) {
        CommandTemplateEntity e = new CommandTemplateEntity();
        apply(e, req);
        e.setEnabled(req.enabled() == null || req.enabled());
        e.setCreatedBy(user.getId());
        e.setCreatedByName(user.getUsername());
        e.setCreatedAt(LocalDateTime.now());
        e.setUpdatedByName(user.getUsername());
        e.setUpdatedAt(LocalDateTime.now());
        try {
            mapper.insert(e);
        } catch (DuplicateKeyException ex) {
            throw BizException.conflict("模板名称已存在");
        }
        return view(e);
    }

    @Audited(value = "COMMAND_TEMPLATE_UPDATE", target = "#id")
    public TemplateView update(LoginUser user, long id, TemplateRequest req) {
        CommandTemplateEntity e = load(id);
        apply(e, req);
        if (req.enabled() != null) {
            e.setEnabled(req.enabled());
        }
        e.setUpdatedByName(user.getUsername());
        e.setUpdatedAt(LocalDateTime.now());
        try {
            mapper.updateById(e);
        } catch (DuplicateKeyException ex) {
            throw BizException.conflict("模板名称已存在");
        }
        return view(e);
    }

    @Audited(value = "COMMAND_TEMPLATE_UPDATE", target = "#id", detail = "#enabled ? 'enable' : 'disable'")
    public TemplateView setEnabled(LoginUser user, long id, boolean enabled) {
        CommandTemplateEntity e = load(id);
        e.setEnabled(enabled);
        e.setUpdatedByName(user.getUsername());
        e.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(e);
        return view(e);
    }

    @Audited(value = "COMMAND_TEMPLATE_DELETE", target = "#id")
    public void delete(long id) {
        load(id);
        mapper.deleteById(id);
    }

    /** 渲染并执行：与控制台原始命令相同的授权、确认、历史与审计。 */
    public ConsoleService.ExecuteResult execute(LoginUser user, NodeInfo node, long id, Map<String, String> values,
                                                ConsoleService.Mode mode, boolean confirmed) {
        CommandTemplateEntity e = load(id);
        if (!Boolean.TRUE.equals(e.getEnabled())) {
            throw BizException.badRequest("模板已停用");
        }
        String command = TemplateRenderer.render(e.getCommandTemplate(), params(e), values);
        return consoleService.execute(user, node, command, mode, confirmed);
    }

    /** 预览渲染结果与风险（不执行）。values 为空时用样例值。 */
    public Preview preview(String template, List<Param> params, Map<String, String> values) {
        TemplateRenderer.validateDefinition(template, params);
        String command = values == null || values.isEmpty() ? TemplateRenderer.sample(template, params)
                : TemplateRenderer.render(template, params, values);
        CommandRisk risk = authorizer.classify(command);
        return new Preview(command, risk.level(), risk.reason(), List.copyOf(risk.permissions()));
    }

    // ------------------------------------------------------------------ internals

    private void apply(CommandTemplateEntity e, TemplateRequest req) {
        if (req == null) {
            throw BizException.badRequest("请求不能为空");
        }
        e.setName(Validators.safeText(trim(req.name()), "模板名称", 64));
        e.setCategory(StringUtils.hasText(req.category()) ? Validators.safeText(req.category().trim(), "分类", 32) : "自定义");
        e.setDescription(StringUtils.hasText(req.description()) ? Validators.safeText(req.description().trim(), "说明", 500) : null);
        List<Param> params = req.params() == null ? List.of() : req.params().stream()
                .map(p -> new Param(trim(p.name()), StringUtils.hasText(p.label()) ? p.label().trim() : trim(p.name()),
                        p.type(), p.required(), StringUtils.hasText(p.description()) ? p.description().trim() : null))
                .toList();
        String template = trim(req.template());
        TemplateRenderer.validateDefinition(template, params);
        CommandRisk risk = authorizer.classify(TemplateRenderer.sample(template, params));
        if (risk.level() == RiskLevel.FORBIDDEN) {
            throw BizException.badRequest("模板命令禁止执行：" + risk.reason());
        }
        e.setCommandTemplate(template);
        e.setParams(json.writeValueAsString(params));
        e.setExample(StringUtils.hasText(req.example()) ? Validators.safeText(req.example().trim(), "示例", 1000) : null);
        e.setBgapiSuggested(Boolean.TRUE.equals(req.bgapiSuggested()));
    }

    private CommandTemplateEntity load(long id) {
        CommandTemplateEntity e = mapper.selectById(id);
        if (e == null) {
            throw BizException.notFound("命令模板不存在");
        }
        return e;
    }

    private List<Param> params(CommandTemplateEntity e) {
        return e.getParams() == null || e.getParams().isBlank() ? List.of() : json.readValue(e.getParams(), PARAMS);
    }

    private TemplateView view(CommandTemplateEntity e) {
        List<Param> params = params(e);
        CommandRisk risk = authorizer.classify(TemplateRenderer.sample(e.getCommandTemplate(), params));
        return new TemplateView(e.getId(), e.getName(), e.getCategory(), e.getDescription(), e.getCommandTemplate(),
                params, e.getExample(), Boolean.TRUE.equals(e.getBgapiSuggested()), Boolean.TRUE.equals(e.getEnabled()),
                risk.level(), risk.reason(), e.getCreatedByName(), e.getCreatedAt(), e.getUpdatedByName(), e.getUpdatedAt());
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }
}
