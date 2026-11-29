-- 告警管理：规则、告警记录、节点维护窗口 (MySQL)

CREATE TABLE fs_alarm_rule (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    name            VARCHAR(64)   NOT NULL,
    alarm_type      VARCHAR(32)   NOT NULL,
    severity        VARCHAR(16)   NOT NULL,
    enabled         BOOLEAN       NOT NULL DEFAULT TRUE,
    builtin         BOOLEAN       NOT NULL DEFAULT FALSE,
    scope_type      VARCHAR(16)   NOT NULL,
    scope_id        BIGINT,
    threshold_value DOUBLE,
    threshold_mode  VARCHAR(16)   NOT NULL,
    recovery_value  DOUBLE,
    duration_sec    INT           NOT NULL DEFAULT 0,
    recovery_sec    INT           NOT NULL DEFAULT 0,
    cooldown_min    INT           NOT NULL DEFAULT 0,
    params          VARCHAR(2000),
    description     VARCHAR(500),
    created_by_name VARCHAR(64),
    created_at      DATETIME      NOT NULL,
    updated_by_name VARCHAR(64),
    updated_at      DATETIME      NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fs_alarm_rule_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_alarm_record (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    active_key     VARCHAR(400),
    rule_id        BIGINT        NOT NULL,
    rule_name      VARCHAR(64)   NOT NULL,
    alarm_type     VARCHAR(32)   NOT NULL,
    severity       VARCHAR(16)   NOT NULL,
    node_id        BIGINT        NOT NULL,
    node_name      VARCHAR(64),
    object_key     VARCHAR(255)  NOT NULL,
    status         VARCHAR(16)   NOT NULL,
    message        VARCHAR(1000),
    trigger_value  VARCHAR(64),
    last_value     VARCHAR(64),
    occurrence     INT           NOT NULL DEFAULT 1,
    pending_since  DATETIME,
    fired_at       DATETIME      NOT NULL,
    last_seen_at   DATETIME      NOT NULL,
    resolved_at    DATETIME,
    resolve_reason VARCHAR(500),
    duration_sec   BIGINT,
    acked          BOOLEAN       NOT NULL DEFAULT FALSE,
    acked_by       VARCHAR(64),
    acked_at       DATETIME,
    ack_comment    VARCHAR(500),
    PRIMARY KEY (id),
    UNIQUE KEY uk_fs_alarm_record_active (active_key),
    KEY idx_fs_alarm_record_status (status, fired_at),
    KEY idx_fs_alarm_record_node (node_id, fired_at),
    KEY idx_fs_alarm_record_fired (fired_at),
    KEY idx_fs_alarm_record_resolved (resolved_at),
    KEY idx_fs_alarm_record_object (rule_id, node_id, object_key, resolved_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE fs_alarm_maintenance (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    node_id        BIGINT        NOT NULL,
    node_name      VARCHAR(64),
    reason         VARCHAR(500)  NOT NULL,
    starts_at      DATETIME      NOT NULL,
    ends_at        DATETIME      NOT NULL,
    ended_early_at DATETIME,
    created_by     VARCHAR(64),
    created_at     DATETIME      NOT NULL,
    PRIMARY KEY (id),
    KEY idx_fs_alarm_maintenance_node (node_id, ends_at),
    KEY idx_fs_alarm_maintenance_ends (ends_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- 预置规则：启用的基础告警与默认停用的阈值样例（H2 / MySQL 共用相同语句）
INSERT INTO fs_alarm_rule (name, alarm_type, severity, enabled, builtin, scope_type, threshold_value, threshold_mode,
                           recovery_value, duration_sec, recovery_sec, cooldown_min, description, created_by_name,
                           created_at, updated_at) VALUES
('节点离线',           'NODE_OFFLINE',        'CRITICAL', TRUE,  TRUE, 'ALL', NULL, 'NONE',     NULL, 60,  0,  5,  'ESL 连接断开持续 60 秒', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('ESL 认证失败',       'AUTH_FAILED',         'CRITICAL', TRUE,  TRUE, 'ALL', NULL, 'NONE',     NULL, 0,   0,  5,  'ESL 认证失败或被 ACL 拒绝，需修正配置后手动重连', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('状态查询失败',       'STATUS_QUERY_FAILED', 'WARNING',  TRUE,  TRUE, 'ALL', 3,    'ABSOLUTE', 1,    0,   0,  5,  '基础状态采集连续失败 3 次', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('后台采集失败',       'COLLECT_FAILURE',     'WARNING',  TRUE,  TRUE, 'ALL', 3,    'ABSOLUTE', 1,    0,   0,  5,  'Channel 计数 / Sofia / 网关 / 能力探测采集连续失败 3 次', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('网关异常',           'GATEWAY_ABNORMAL',    'WARNING',  TRUE,  TRUE, 'ALL', NULL, 'AUTO',     NULL, 120, 60, 10, '网关注册失败 / 超时或 ping 不可达持续 120 秒（NOREG 不视为异常）', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('Profile 异常',       'PROFILE_ABNORMAL',    'CRITICAL', TRUE,  TRUE, 'ALL', NULL, 'NONE',     NULL, 60,  0,  5,  'Profile 非 RUNNING 或曾运行的 Profile 已停止，持续 60 秒', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('Channel 数过高',     'CHANNEL_THRESHOLD',   'WARNING',  FALSE, TRUE, 'ALL', 80,   'PERCENT',  70,   60,  60, 10, 'Channel 数达到最大会话数的 80%（样例，默认停用）', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('SPS 过高',           'SPS_THRESHOLD',       'WARNING',  FALSE, TRUE, 'ALL', 80,   'PERCENT',  70,   60,  60, 10, '每秒新建会话数达到上限的 80%（样例，默认停用）', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('ESL 命令失败率过高', 'API_TIMEOUT',         'WARNING',  FALSE, TRUE, 'ALL', 20,   'PERCENT',  10,   120, 60, 10, '最近 ESL 命令中超时 / 断线比例达到 20%（样例，默认停用）', 'system', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);
