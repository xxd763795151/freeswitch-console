-- SIP Trace 会话：记录平台开启 / 关闭 siptrace 的归属，用于平台重启或连接中断后补发关闭 (H2)

CREATE TABLE fs_sip_trace_session (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id     VARCHAR(64)   NOT NULL,
    node_id        BIGINT        NOT NULL,
    node_name      VARCHAR(64),
    profile        VARCHAR(128)  NOT NULL,
    mode           VARCHAR(16)   NOT NULL,
    status         VARCHAR(16)   NOT NULL,
    turned_on      BOOLEAN       DEFAULT FALSE NOT NULL,
    off_status     VARCHAR(16),
    off_attempts   INT           DEFAULT 0 NOT NULL,
    off_error      VARCHAR(500),
    off_at         TIMESTAMP,
    user_id        BIGINT,
    username       VARCHAR(64),
    started_at     TIMESTAMP     NOT NULL,
    lease_until    TIMESTAMP     NOT NULL,
    max_until      TIMESTAMP     NOT NULL,
    ended_at       TIMESTAMP,
    end_reason     VARCHAR(500),
    stopped_by     VARCHAR(64),
    captured_count INT           DEFAULT 0 NOT NULL,
    dropped_count  INT           DEFAULT 0 NOT NULL,
    updated_at     TIMESTAMP     NOT NULL,
    CONSTRAINT uk_fs_sip_trace_session_request UNIQUE (request_id)
);
CREATE INDEX idx_fs_sip_trace_session_node ON fs_sip_trace_session (node_id, profile, status);
CREATE INDEX idx_fs_sip_trace_session_off ON fs_sip_trace_session (off_status);
CREATE INDEX idx_fs_sip_trace_session_started ON fs_sip_trace_session (started_at);
CREATE INDEX idx_fs_sip_trace_session_ended ON fs_sip_trace_session (ended_at);
