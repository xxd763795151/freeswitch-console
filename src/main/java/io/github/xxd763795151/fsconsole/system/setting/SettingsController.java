package io.github.xxd763795151.fsconsole.system.setting;

import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/settings")
@PreAuthorize("hasAuthority('setting:manage')")
public class SettingsController {

    private final SettingsService settingsService;
    private final AuditService auditService;

    public SettingsController(SettingsService settingsService, AuditService auditService) {
        this.settingsService = settingsService;
        this.auditService = auditService;
    }

    @GetMapping
    public Result<List<SettingsService.SettingView>> list() {
        return Result.ok(settingsService.all());
    }

    @PutMapping
    public Result<List<String>> update(@RequestBody Map<String, String> changes) {
        long start = System.currentTimeMillis();
        List<Setting> changed = settingsService.update(changes);
        List<String> keys = changed.stream().map(Setting::key).toList();
        if (!changed.isEmpty()) {
            StringBuilder detail = new StringBuilder();
            changed.forEach(s -> detail.append(s.key()).append('=').append(settingsService.string(s)).append("; "));
            auditService.record("SETTING_UPDATE", null, String.join(",", keys), detail.toString(), true,
                    "成功", System.currentTimeMillis() - start);
        }
        return Result.ok(keys);
    }
}
