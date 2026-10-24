package io.github.xxd763795151.fsconsole.retention;

import io.github.xxd763795151.fsconsole.common.Result;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/retention")
@PreAuthorize("hasAuthority('setting:manage')")
public class RetentionController {

    private final RetentionService retentionService;

    public RetentionController(RetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @GetMapping("/last")
    public Result<RetentionService.CleanupReport> last() {
        return Result.ok(retentionService.lastReport());
    }

    @PostMapping("/run")
    public Result<RetentionService.CleanupReport> run() {
        return Result.ok(retentionService.runNow());
    }
}
