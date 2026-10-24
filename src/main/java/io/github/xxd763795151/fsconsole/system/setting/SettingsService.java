package io.github.xxd763795151.fsconsole.system.setting;

import io.github.xxd763795151.fsconsole.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 运行参数。启动时从数据库加载到内存，读取不访问数据库；数据库不可用时使用默认值。
 */
@Service
@DependsOnDatabaseInitialization
public class SettingsService {

    private static final Logger log = LoggerFactory.getLogger(SettingsService.class);

    private final SettingMapper mapper;
    private final ApplicationEventPublisher publisher;
    private final Map<Setting, String> values = new ConcurrentHashMap<>();

    public SettingsService(SettingMapper mapper, ApplicationEventPublisher publisher) {
        this.mapper = mapper;
        this.publisher = publisher;
        reload();
    }

    public final void reload() {
        try {
            for (SettingEntity entity : mapper.selectList(null)) {
                Setting setting = Setting.byKey(entity.getSettingKey());
                if (setting != null && entity.getSettingValue() != null) {
                    values.put(setting, entity.getSettingValue());
                }
            }
        } catch (RuntimeException e) {
            log.warn("加载系统设置失败，使用默认值: {}", e.getMessage());
        }
    }

    public String string(Setting setting) {
        return values.getOrDefault(setting, setting.defaultValue());
    }

    public int intValue(Setting setting) {
        try {
            return Integer.parseInt(string(setting).trim());
        } catch (NumberFormatException e) {
            return Integer.parseInt(setting.defaultValue());
        }
    }

    public boolean bool(Setting setting) {
        return Boolean.parseBoolean(string(setting).trim());
    }

    public Duration seconds(Setting setting) {
        return Duration.ofSeconds(intValue(setting));
    }

    public List<String> list(Setting setting) {
        String value = string(setting);
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public List<SettingView> all() {
        List<SettingView> result = new ArrayList<>();
        for (Setting s : Setting.values()) {
            result.add(new SettingView(s.key(), s.category(), s.label(), s.type().name(), string(s),
                    s.defaultValue(), s.min(), s.max(), s.apply().name()));
        }
        return result;
    }

    /** 批量更新，先整体校验再写入。返回变更的设置项。 */
    public List<Setting> update(Map<String, String> changes) {
        Map<Setting, String> validated = new LinkedHashMap<>();
        changes.forEach((key, raw) -> {
            Setting setting = Setting.byKey(key);
            if (setting == null) {
                throw BizException.badRequest("未知设置项: " + key);
            }
            validated.put(setting, validate(setting, raw));
        });
        List<Setting> changed = new ArrayList<>();
        validated.forEach((setting, value) -> {
            if (value.equals(string(setting))) {
                return;
            }
            SettingEntity entity = new SettingEntity();
            entity.setSettingKey(setting.key());
            entity.setSettingValue(value);
            entity.setUpdatedAt(LocalDateTime.now());
            if (mapper.updateById(entity) == 0) {
                mapper.insert(entity);
            }
            values.put(setting, value);
            changed.add(setting);
        });
        if (!changed.isEmpty()) {
            publisher.publishEvent(new SettingsChangedEvent(changed));
        }
        return changed;
    }

    private static String validate(Setting setting, String raw) {
        String value = raw == null ? "" : raw.trim();
        switch (setting.type()) {
            case INT -> {
                long v;
                try {
                    v = Long.parseLong(value);
                } catch (NumberFormatException e) {
                    throw BizException.badRequest(setting.label() + " 必须是整数");
                }
                if (v < setting.min() || v > setting.max()) {
                    throw BizException.badRequest(setting.label() + " 取值范围为 " + setting.min() + " ~ " + setting.max());
                }
            }
            case BOOL -> {
                if (!"true".equals(value) && !"false".equals(value)) {
                    throw BizException.badRequest(setting.label() + " 必须是 true 或 false");
                }
            }
            case LIST, STRING -> {
                if (value.length() > 2000 || value.indexOf('\n') >= 0 || value.contains("${")) {
                    throw BizException.badRequest(setting.label() + " 包含非法内容");
                }
            }
        }
        return value;
    }

    public record SettingView(String key, String category, String label, String type, String value,
                              String defaultValue, long min, long max, String apply) {
    }

    public record SettingsChangedEvent(List<Setting> changed) {
    }
}
