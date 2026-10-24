-- SIP 终端测试 (MySQL)

CREATE TABLE fs_sip_test_task (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    request_id       VARCHAR(64)   NOT NULL,
    test_type        VARCHAR(16)   NOT NULL,
    phase            VARCHAR(32)   NOT NULL,
    result           VARCHAR(16),
    unconfirmed      BOOLEAN       NOT NULL DEFAULT FALSE,
    result_msg       VARCHAR(1000),
    user_id          BIGINT,
    username         VARCHAR(64),
    node_id          BIGINT        NOT NULL,
    node_name        VARCHAR(64),
    a_profile        VARCHAR(128)  NOT NULL,
    a_user           VARCHAR(255)  NOT NULL,
    a_contact        VARCHAR(1000) NOT NULL,
    a_call_id        VARCHAR(255)  NOT NULL,
    b_profile        VARCHAR(128),
    b_user           VARCHAR(255),
    b_contact        VARCHAR(1000),
    b_call_id        VARCHAR(255),
    audio            VARCHAR(1000),
    loops            INT,
    played_count     INT,
    ring_timeout_a   INT           NOT NULL,
    ring_timeout_b   INT,
    max_duration_sec INT           NOT NULL,
    caller_id_name   VARCHAR(64),
    caller_id_number VARCHAR(64),
    uuid_a           VARCHAR(36)   NOT NULL,
    uuid_b           VARCHAR(36),
    job_uuid         VARCHAR(64),
    a_answered_at    DATETIME,
    b_answered_at    DATETIME,
    bridged_at       DATETIME,
    a_hangup_cause   VARCHAR(64),
    b_hangup_cause   VARCHAR(64),
    a_detail         VARCHAR(500),
    b_detail         VARCHAR(500),
    cancel_requested BOOLEAN       NOT NULL DEFAULT FALSE,
    started_at       DATETIME      NOT NULL,
    ended_at         DATETIME,
    duration_ms      BIGINT,
    updated_at       DATETIME      NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fs_sip_test_task_request (request_id),
    KEY idx_fs_sip_test_task_node (node_id, started_at),
    KEY idx_fs_sip_test_task_started (started_at),
    KEY idx_fs_sip_test_task_uuid_a (uuid_a)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

INSERT INTO sys_permission (code, name, category, sort) VALUES
('sip:test:playback', '终端放音测试', 'SIP 管理', 43),
('sip:test:bridge',   '双终端通话测试', 'SIP 管理', 44),
('sip:test:stop',     '结束终端测试', 'SIP 管理', 45);

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code IN ('SUPER_ADMIN', 'OPS_ADMIN')
  AND p.code IN ('sip:test:playback', 'sip:test:bridge', 'sip:test:stop');
