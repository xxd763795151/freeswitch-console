package io.github.xxd763795151.fsconsole.console;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRisk;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/console")
@PreAuthorize("hasAuthority('command:execute')")
public class ConsoleController {

    private final ConsoleService consoleService;
    private final NodeAccessService access;
    private final CommandAuthorizer authorizer;

    public ConsoleController(ConsoleService consoleService, NodeAccessService access, CommandAuthorizer authorizer) {
        this.consoleService = consoleService;
        this.access = access;
        this.authorizer = authorizer;
    }

    @PostMapping("/execute")
    public Result<ConsoleService.ExecuteResult> execute(@RequestBody ExecuteRequest body) {
        return Result.ok(consoleService.execute(SecurityUtils.currentUser(), access.check(body.nodeId()),
                body.command(), body.mode(), body.confirmed()));
    }

    /** 执行常用命令模板：参数按类型校验后渲染为命令，再走与原始命令相同的授权流程。 */
    @PostMapping("/template")
    public Result<ConsoleService.ExecuteResult> template(@RequestBody TemplateRequest body) {
        CommandCatalog.Entry entry = CommandCatalog.find(body.templateId())
                .orElseThrow(() -> BizException.notFound("命令模板不存在"));
        String command = CommandCatalog.render(entry, body.params());
        return Result.ok(consoleService.execute(SecurityUtils.currentUser(), access.check(body.nodeId()),
                command, body.mode(), body.confirmed()));
    }

    /** 预览命令的风险等级（不执行），与执行时的判定一致（含关键模块保护）。 */
    @PostMapping("/classify")
    public Result<CommandRisk> classify(@RequestBody Map<String, String> body) {
        return Result.ok(authorizer.classify(body.getOrDefault("command", "")));
    }

    @GetMapping("/catalog")
    public Result<List<CommandCatalog.Entry>> catalog() {
        return Result.ok(CommandCatalog.all());
    }

    @GetMapping("/jobs/{jobUuid}")
    public Result<ConsoleService.JobState> job(@PathVariable String jobUuid) {
        return Result.ok(consoleService.job(SecurityUtils.currentUser(), jobUuid));
    }

    /** 默认只返回自己的命令历史；具备 command:history 且 all=true 时返回全部。 */
    @GetMapping("/history")
    public Result<PageResult<CommandHistoryEntity>> history(@RequestParam(defaultValue = "1") long page,
                                                            @RequestParam(defaultValue = "20") long size,
                                                            @RequestParam(required = false) Long nodeId,
                                                            @RequestParam(required = false) String keyword,
                                                            @RequestParam(required = false) String status,
                                                            @RequestParam(required = false) String mode,
                                                            @RequestParam(defaultValue = "false") boolean all) {
        if (nodeId != null) {
            access.check(nodeId);
        }
        return Result.ok(consoleService.history(SecurityUtils.currentUser(), page, Math.min(size, 200), nodeId,
                keyword, status, mode, all));
    }

    public record ExecuteRequest(Long nodeId, String command, ConsoleService.Mode mode, boolean confirmed) {
    }

    public record TemplateRequest(Long nodeId, String templateId, Map<String, String> params,
                                  ConsoleService.Mode mode, boolean confirmed) {
    }
}
