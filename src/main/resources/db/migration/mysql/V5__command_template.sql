-- 可管理的命令模板 (MySQL)

CREATE TABLE fs_command_template (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    name             VARCHAR(64)   NOT NULL,
    category         VARCHAR(32)   NOT NULL,
    description      VARCHAR(500),
    command_template VARCHAR(1000) NOT NULL,
    params           VARCHAR(4000) NOT NULL,
    example          VARCHAR(1000),
    bgapi_suggested  BOOLEAN       NOT NULL DEFAULT FALSE,
    enabled          BOOLEAN       NOT NULL DEFAULT TRUE,
    created_by       BIGINT,
    created_by_name  VARCHAR(64),
    created_at       DATETIME      NOT NULL,
    updated_by_name  VARCHAR(64),
    updated_at       DATETIME      NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fs_command_template_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
