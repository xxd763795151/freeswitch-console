-- 运维任务（批量任务 / 健康检查）(H2)

CREATE TABLE fs_ops_task (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id       VARCHAR(64)   NOT NULL,
    op_type          VARCHAR(32)   NOT NULL,
    title            VARCHAR(200)  NOT NULL,
    command          VARCHAR(1000),
    risk_level       VARCHAR(16)   NOT NULL,
    status           VARCHAR(16)   NOT NULL,
    status_note      VARCHAR(500),
    cancel_requested BOOLEAN       DEFAULT FALSE NOT NULL,
    stop_on_failure  BOOLEAN       DEFAULT FALSE NOT NULL,
    total_count      INT           NOT NULL,
    success_count    INT           DEFAULT 0 NOT NULL,
    failed_count     INT           DEFAULT 0 NOT NULL,
    cancelled_count  INT           DEFAULT 0 NOT NULL,
    max_concurrency  INT           NOT NULL,
    timeout_sec      INT           NOT NULL,
    user_id          BIGINT,
    username         VARCHAR(64),
    client_ip        VARCHAR(64),
    created_at       TIMESTAMP     NOT NULL,
    started_at       TIMESTAMP,
    finished_at      TIMESTAMP,
    updated_at       TIMESTAMP     NOT NULL,
    CONSTRAINT uk_fs_ops_task_request UNIQUE (request_id)
);
CREATE INDEX idx_fs_ops_task_created ON fs_ops_task (created_at);
CREATE INDEX idx_fs_ops_task_user ON fs_ops_task (user_id, created_at);
CREATE INDEX idx_fs_ops_task_status ON fs_ops_task (status, created_at);
CREATE INDEX idx_fs_ops_task_finished ON fs_ops_task (finished_at);

CREATE TABLE fs_ops_task_item (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id        BIGINT        NOT NULL,
    node_id        BIGINT        NOT NULL,
    node_name      VARCHAR(64),
    seq            INT           NOT NULL,
    status         VARCHAR(16)   NOT NULL,
    result_type    VARCHAR(16),
    result_summary VARCHAR(1000),
    result_text    CLOB,
    truncated      BOOLEAN       DEFAULT FALSE NOT NULL,
    error_msg      VARCHAR(1000),
    command_count  INT           DEFAULT 0 NOT NULL,
    started_at     TIMESTAMP,
    finished_at    TIMESTAMP,
    duration_ms    BIGINT,
    updated_at     TIMESTAMP     NOT NULL
);
CREATE INDEX idx_fs_ops_task_item_task ON fs_ops_task_item (task_id, seq);
CREATE INDEX idx_fs_ops_task_item_node ON fs_ops_task_item (node_id, task_id);
