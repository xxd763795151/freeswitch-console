-- 可管理的命令模板 (H2)

CREATE TABLE fs_command_template (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    name             VARCHAR(64)   NOT NULL,
    category         VARCHAR(32)   NOT NULL,
    description      VARCHAR(500),
    command_template VARCHAR(1000) NOT NULL,
    params           VARCHAR(4000) NOT NULL,
    example          VARCHAR(1000),
    bgapi_suggested  BOOLEAN       DEFAULT FALSE NOT NULL,
    enabled          BOOLEAN       DEFAULT TRUE NOT NULL,
    created_by       BIGINT,
    created_by_name  VARCHAR(64),
    created_at       TIMESTAMP     NOT NULL,
    updated_by_name  VARCHAR(64),
    updated_at       TIMESTAMP     NOT NULL,
    CONSTRAINT uk_fs_command_template_name UNIQUE (name)
);
