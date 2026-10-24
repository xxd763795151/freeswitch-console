-- FreeSWITCH Console V1.0 schema (MySQL)

CREATE TABLE fs_node (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    name               VARCHAR(64)  NOT NULL,
    description        VARCHAR(255),
    host               VARCHAR(255) NOT NULL,
    port               INT          NOT NULL DEFAULT 8021,
    password_enc       VARCHAR(512) NOT NULL,
    enabled            BOOLEAN      NOT NULL DEFAULT TRUE,
    connect_timeout_ms INT          NOT NULL DEFAULT 5000,
    command_timeout_ms INT          NOT NULL DEFAULT 15000,
    created_at         DATETIME     NOT NULL,
    updated_at         DATETIME     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fs_node_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_node_group (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    name        VARCHAR(64) NOT NULL,
    description VARCHAR(255),
    created_at  DATETIME    NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fs_node_group_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_node_group_rel (
    node_id  BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    PRIMARY KEY (node_id, group_id),
    KEY idx_fs_node_group_rel_group (group_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_node_tag (
    id   BIGINT      NOT NULL AUTO_INCREMENT,
    name VARCHAR(64) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fs_node_tag_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_node_tag_rel (
    node_id BIGINT NOT NULL,
    tag_id  BIGINT NOT NULL,
    PRIMARY KEY (node_id, tag_id),
    KEY idx_fs_node_tag_rel_tag (tag_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_node_conn_log (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    node_id    BIGINT      NOT NULL,
    from_state VARCHAR(32),
    to_state   VARCHAR(32) NOT NULL,
    message    VARCHAR(512),
    created_at DATETIME    NOT NULL,
    PRIMARY KEY (id),
    KEY idx_fs_node_conn_log_node (node_id, created_at),
    KEY idx_fs_node_conn_log_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_metric_sample (
    id             BIGINT  NOT NULL AUTO_INCREMENT,
    node_id        BIGINT  NOT NULL,
    sample_time    BIGINT  NOT NULL,
    online         BOOLEAN NOT NULL,
    channels       INT,
    channels_max   INT,
    calls          INT,
    sps            INT,
    sps_max        INT,
    max_sessions   INT,
    gateway_up     INT,
    gateway_down   INT,
    api_latency_ms INT,
    reconnects     INT,
    PRIMARY KEY (id),
    KEY idx_fs_metric_sample_node_time (node_id, sample_time),
    KEY idx_fs_metric_sample_time (sample_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_operation_audit (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    user_id     BIGINT,
    username    VARCHAR(64),
    client_ip   VARCHAR(64),
    op_type     VARCHAR(64) NOT NULL,
    node_id     BIGINT,
    node_name   VARCHAR(64),
    target      VARCHAR(255),
    detail      VARCHAR(2000),
    success     BOOLEAN     NOT NULL,
    result_msg  VARCHAR(1000),
    duration_ms BIGINT,
    created_at  DATETIME    NOT NULL,
    PRIMARY KEY (id),
    KEY idx_fs_operation_audit_created (created_at),
    KEY idx_fs_operation_audit_user (user_id),
    KEY idx_fs_operation_audit_node (node_id),
    KEY idx_fs_operation_audit_type (op_type)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_command_history (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    user_id        BIGINT,
    username       VARCHAR(64),
    node_id        BIGINT,
    node_name      VARCHAR(64),
    command        VARCHAR(1000) NOT NULL,
    mode           VARCHAR(16)   NOT NULL,
    risk_level     VARCHAR(16)   NOT NULL,
    status         VARCHAR(16)   NOT NULL,
    duration_ms    BIGINT,
    job_uuid       VARCHAR(64),
    result_summary VARCHAR(1000),
    created_at     DATETIME      NOT NULL,
    PRIMARY KEY (id),
    KEY idx_fs_command_history_created (created_at),
    KEY idx_fs_command_history_user (user_id),
    KEY idx_fs_command_history_job (job_uuid)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE sys_user (
    id                   BIGINT       NOT NULL AUTO_INCREMENT,
    username             VARCHAR(64)  NOT NULL,
    password_hash        VARCHAR(255) NOT NULL,
    display_name         VARCHAR(64),
    enabled              BOOLEAN      NOT NULL DEFAULT TRUE,
    must_change_password BOOLEAN      NOT NULL DEFAULT FALSE,
    last_login_at        DATETIME,
    last_login_ip        VARCHAR(64),
    created_at           DATETIME     NOT NULL,
    updated_at           DATETIME     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sys_user_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE sys_role (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    code        VARCHAR(64) NOT NULL,
    name        VARCHAR(64) NOT NULL,
    description VARCHAR(255),
    builtin     BOOLEAN     NOT NULL DEFAULT FALSE,
    all_nodes   BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at  DATETIME    NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sys_role_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE sys_permission (
    id       BIGINT      NOT NULL AUTO_INCREMENT,
    code     VARCHAR(64) NOT NULL,
    name     VARCHAR(64) NOT NULL,
    category VARCHAR(64) NOT NULL,
    sort     INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sys_permission_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE sys_user_role (
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, role_id),
    KEY idx_sys_user_role_role (role_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE sys_role_permission (
    role_id       BIGINT NOT NULL,
    permission_id BIGINT NOT NULL,
    PRIMARY KEY (role_id, permission_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE sys_role_node_group (
    role_id  BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    PRIMARY KEY (role_id, group_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE sys_setting (
    setting_key   VARCHAR(128)  NOT NULL,
    setting_value VARCHAR(2000),
    updated_at    DATETIME      NOT NULL,
    PRIMARY KEY (setting_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
