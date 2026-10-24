-- FreeSWITCH Console V1.0 schema (H2)

CREATE TABLE fs_node (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    name               VARCHAR(64)  NOT NULL,
    description        VARCHAR(255),
    host               VARCHAR(255) NOT NULL,
    port               INT          DEFAULT 8021 NOT NULL,
    password_enc       VARCHAR(512) NOT NULL,
    enabled            BOOLEAN      DEFAULT TRUE NOT NULL,
    connect_timeout_ms INT          DEFAULT 5000 NOT NULL,
    command_timeout_ms INT          DEFAULT 15000 NOT NULL,
    created_at         TIMESTAMP    NOT NULL,
    updated_at         TIMESTAMP    NOT NULL,
    CONSTRAINT uk_fs_node_name UNIQUE (name)
);

CREATE TABLE fs_node_group (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(64) NOT NULL,
    description VARCHAR(255),
    created_at  TIMESTAMP   NOT NULL,
    CONSTRAINT uk_fs_node_group_name UNIQUE (name)
);

CREATE TABLE fs_node_group_rel (
    node_id  BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    PRIMARY KEY (node_id, group_id)
);
CREATE INDEX idx_fs_node_group_rel_group ON fs_node_group_rel (group_id);

CREATE TABLE fs_node_tag (
    id   BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(64) NOT NULL,
    CONSTRAINT uk_fs_node_tag_name UNIQUE (name)
);

CREATE TABLE fs_node_tag_rel (
    node_id BIGINT NOT NULL,
    tag_id  BIGINT NOT NULL,
    PRIMARY KEY (node_id, tag_id)
);
CREATE INDEX idx_fs_node_tag_rel_tag ON fs_node_tag_rel (tag_id);

CREATE TABLE fs_node_conn_log (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id    BIGINT      NOT NULL,
    from_state VARCHAR(32),
    to_state   VARCHAR(32) NOT NULL,
    message    VARCHAR(512),
    created_at TIMESTAMP   NOT NULL
);
CREATE INDEX idx_fs_node_conn_log_node ON fs_node_conn_log (node_id, created_at);
CREATE INDEX idx_fs_node_conn_log_created ON fs_node_conn_log (created_at);

CREATE TABLE fs_metric_sample (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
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
    reconnects     INT
);
CREATE INDEX idx_fs_metric_sample_node_time ON fs_metric_sample (node_id, sample_time);
CREATE INDEX idx_fs_metric_sample_time ON fs_metric_sample (sample_time);

CREATE TABLE fs_operation_audit (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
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
    created_at  TIMESTAMP   NOT NULL
);
CREATE INDEX idx_fs_operation_audit_created ON fs_operation_audit (created_at);
CREATE INDEX idx_fs_operation_audit_user ON fs_operation_audit (user_id);
CREATE INDEX idx_fs_operation_audit_node ON fs_operation_audit (node_id);
CREATE INDEX idx_fs_operation_audit_type ON fs_operation_audit (op_type);

CREATE TABLE fs_command_history (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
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
    created_at     TIMESTAMP     NOT NULL
);
CREATE INDEX idx_fs_command_history_created ON fs_command_history (created_at);
CREATE INDEX idx_fs_command_history_user ON fs_command_history (user_id);
CREATE INDEX idx_fs_command_history_job ON fs_command_history (job_uuid);

CREATE TABLE sys_user (
    id                   BIGINT AUTO_INCREMENT PRIMARY KEY,
    username             VARCHAR(64)  NOT NULL,
    password_hash        VARCHAR(255) NOT NULL,
    display_name         VARCHAR(64),
    enabled              BOOLEAN      DEFAULT TRUE NOT NULL,
    must_change_password BOOLEAN      DEFAULT FALSE NOT NULL,
    last_login_at        TIMESTAMP,
    last_login_ip        VARCHAR(64),
    created_at           TIMESTAMP    NOT NULL,
    updated_at           TIMESTAMP    NOT NULL,
    CONSTRAINT uk_sys_user_username UNIQUE (username)
);

CREATE TABLE sys_role (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    code        VARCHAR(64) NOT NULL,
    name        VARCHAR(64) NOT NULL,
    description VARCHAR(255),
    builtin     BOOLEAN     DEFAULT FALSE NOT NULL,
    all_nodes   BOOLEAN     DEFAULT TRUE NOT NULL,
    created_at  TIMESTAMP   NOT NULL,
    CONSTRAINT uk_sys_role_code UNIQUE (code)
);

CREATE TABLE sys_permission (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    code     VARCHAR(64) NOT NULL,
    name     VARCHAR(64) NOT NULL,
    category VARCHAR(64) NOT NULL,
    sort     INT         DEFAULT 0 NOT NULL,
    CONSTRAINT uk_sys_permission_code UNIQUE (code)
);

CREATE TABLE sys_user_role (
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, role_id)
);
CREATE INDEX idx_sys_user_role_role ON sys_user_role (role_id);

CREATE TABLE sys_role_permission (
    role_id       BIGINT NOT NULL,
    permission_id BIGINT NOT NULL,
    PRIMARY KEY (role_id, permission_id)
);

CREATE TABLE sys_role_node_group (
    role_id  BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    PRIMARY KEY (role_id, group_id)
);

CREATE TABLE sys_setting (
    setting_key   VARCHAR(128) PRIMARY KEY,
    setting_value VARCHAR(2000),
    updated_at    TIMESTAMP    NOT NULL
);
