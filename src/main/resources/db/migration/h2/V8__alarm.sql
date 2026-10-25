-- 告警管理：规则、告警记录、节点维护窗口 (H2)

CREATE TABLE fs_alarm_rule (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    name            VARCHAR(64)   NOT NULL,
    alarm_type      VARCHAR(32)   NOT NULL,
    severity        VARCHAR(16)   NOT NULL,
    enabled         BOOLEAN       DEFAULT TRUE NOT NULL,
    builtin         BOOLEAN       DEFAULT FALSE NOT NULL,
    scope_type      VARCHAR(16)   NOT NULL,
    scope_id        BIGINT,
    threshold_value DOUBLE,
    threshold_mode  VARCHAR(16)   NOT NULL,
    recovery_value  DOUBLE,
    duration_sec    INT           DEFAULT 0 NOT NULL,
    recovery_sec    INT           DEFAULT 0 NOT NULL,
    cooldown_min    INT           DEFAULT 0 NOT NULL,
    params          VARCHAR(2000),
    description     VARCHAR(500),
    created_by_name VARCHAR(64),
    created_at      TIMESTAMP     NOT NULL,
    updated_by_name VARCHAR(64),
    updated_at      TIMESTAMP     NOT NULL,
    CONSTRAINT uk_fs_alarm_rule_name UNIQUE (name)
);

CREATE TABLE fs_alarm_record (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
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
    occurrence     INT           DEFAULT 1 NOT NULL,
    pending_since  TIMESTAMP,
    fired_at       TIMESTAMP     NOT NULL,
    last_seen_at   TIMESTAMP     NOT NULL,
    resolved_at    TIMESTAMP,
    resolve_reason VARCHAR(500),
    duration_sec   BIGINT,
    acked          BOOLEAN       DEFAULT FALSE NOT NULL,
    acked_by       VARCHAR(64),
    acked_at       TIMESTAMP,
    ack_comment    VARCHAR(500),
    CONSTRAINT uk_fs_alarm_record_active UNIQUE (active_key)
);
CREATE INDEX idx_fs_alarm_record_status ON fs_alarm_record (status, fired_at);
CREATE INDEX idx_fs_alarm_record_node ON fs_alarm_record (node_id, fired_at);
CREATE INDEX idx_fs_alarm_record_fired ON fs_alarm_record (fired_at);
CREATE INDEX idx_fs_alarm_record_resolved ON fs_alarm_record (resolved_at);
CREATE INDEX idx_fs_alarm_record_object ON fs_alarm_record (rule_id, node_id, object_key, resolved_at);

CREATE TABLE fs_alarm_maintenance (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id        BIGINT        NOT NULL,
    node_name      VARCHAR(64),
    reason         VARCHAR(500)  NOT NULL,
    starts_at      TIMESTAMP     NOT NULL,
    ends_at        TIMESTAMP     NOT NULL,
    ended_early_at TIMESTAMP,
    created_by     VARCHAR(64),
    created_at     TIMESTAMP     NOT NULL
);
CREATE INDEX idx_fs_alarm_maintenance_node ON fs_alarm_maintenance (node_id, ends_at);
CREATE INDEX idx_fs_alarm_maintenance_ends ON fs_alarm_maintenance (ends_at);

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
