package io.github.xxd763795151.fsconsole.console;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("fs_command_template")
public class CommandTemplateEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String category;
    private String description;
    /** 含 ${参数名} 占位符的命令。 */
    private String commandTemplate;
    /** 参数定义 JSON：[{name,label,type,required,description}]。 */
    private String params;
    private String example;
    private Boolean bgapiSuggested;
    private Boolean enabled;
    private Long createdBy;
    private String createdByName;
    private LocalDateTime createdAt;
    private String updatedByName;
    private LocalDateTime updatedAt;
}
