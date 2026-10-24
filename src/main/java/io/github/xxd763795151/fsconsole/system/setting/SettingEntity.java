package io.github.xxd763795151.fsconsole.system.setting;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_setting")
public class SettingEntity {

    @TableId(value = "setting_key", type = IdType.INPUT)
    private String settingKey;
    private String settingValue;
    private LocalDateTime updatedAt;
}
