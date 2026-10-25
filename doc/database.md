# 数据库说明

## 迁移与存储约定

当前有 24 张业务表。默认 H2 文件库位于 `./data/fsconsole.mv.db`，使用 MySQL 兼容模式；MySQL 通过 `mysql` profile 选择。HikariCP 默认池上限 H2 为 10、MySQL 为 20。

Flyway 从 `classpath:db/migration/{vendor}` 加载：

| 版本 | H2 / MySQL 迁移 | 作用 |
| --- | --- | --- |
| V1 | [H2](../src/main/resources/db/migration/h2/V1__init.sql) / [MySQL](../src/main/resources/db/migration/mysql/V1__init.sql) | 创建节点、权限、审计、监控等 16 张基础表 |
| V2 | [H2](../src/main/resources/db/migration/h2/V2__seed.sql) / [MySQL](../src/main/resources/db/migration/mysql/V2__seed.sql) | 插入权限和三个内置角色及授权关系 |
| V3 | [H2](../src/main/resources/db/migration/h2/V3__sip_test.sql) / [MySQL](../src/main/resources/db/migration/mysql/V3__sip_test.sql) | 新增终端测试表及 `sip:test:*` 权限 |
| V4 | [H2](../src/main/resources/db/migration/h2/V4__v15_foundation.sql) / [MySQL](../src/main/resources/db/migration/mysql/V4__v15_foundation.sql) | V1.5 的 12 个权限：SUPER_ADMIN / OPS_ADMIN 全部授予，READ_ONLY 授 `alarm:view`、`task:view`；已有 `command:execute` 的自定义角色补授 `profile/gateway/registration/trace:control` 与 `trace:view`，保留升级前的原始命令能力；`fs_command_history(mode, created_at)` 索引 |
| V5 | [H2](../src/main/resources/db/migration/h2/V5__command_template.sql) / [MySQL](../src/main/resources/db/migration/mysql/V5__command_template.sql) | 命令模板表 |
| V6 | [H2](../src/main/resources/db/migration/h2/V6__ops_task.sql) / [MySQL](../src/main/resources/db/migration/mysql/V6__ops_task.sql) | 运维任务与任务项表 |
| V7 | [H2](../src/main/resources/db/migration/h2/V7__sip_trace.sql) / [MySQL](../src/main/resources/db/migration/mysql/V7__sip_trace.sql) | SIP Trace 会话表 |
| V8 | [H2](../src/main/resources/db/migration/h2/V8__alarm.sql) / [MySQL](../src/main/resources/db/migration/mysql/V8__alarm.sql) | 告警规则、告警记录、维护窗口表及预置规则 |

两库使用一致逻辑结构，H2 时间列为 TIMESTAMP，MySQL 为 DATETIME，MySQL 表使用 InnoDB / utf8mb4。多数实体使用 BIGINT 自增主键，关系表用联合主键，设置表用字符串键。当前没有数据库外键，关系一致性由业务服务和事务维护，不存在自动级联删除保证。

下表只列关键字段和约束；完整类型、长度、非空和全部索引以迁移脚本为准。`fs_*`、`sys_*` 表外还有 Flyway 管理的迁移历史表，不属于这 24 张业务表。

## 节点配置与连接记录（6 张）

| 表 | 关键字段 | 约束与索引 / 说明 |
| --- | --- | --- |
| `fs_node` | `id, name, description, host, port, password_enc, enabled, connect_timeout_ms, command_timeout_ms, created_at, updated_at` | `name` 唯一；端口默认 8021；凭据为加密值，不保存明文 |
| `fs_node_group` | `id, name, description, created_at` | `name` 唯一 |
| `fs_node_group_rel` | `node_id, group_id` | 联合主键；`group_id` 索引用于分组查节点 |
| `fs_node_tag` | `id, name` | `name` 唯一 |
| `fs_node_tag_rel` | `node_id, tag_id` | 联合主键；`tag_id` 索引 |
| `fs_node_conn_log` | `id, node_id, from_state, to_state, message, created_at` | `(node_id, created_at)` 查询节点历史；`created_at` 支持保留清理 |

节点有多个分组和标签。连接状态在运行时维护，`fs_node_conn_log` 是变化记录，不能代替当前在线状态。删除节点时业务服务清理配置关系和运行资源，必要历史不随节点配置级联删除。

## 用户、角色和设置（7 张）

| 表 | 关键字段 | 约束与索引 / 说明 |
| --- | --- | --- |
| `sys_user` | `id, username, password_hash, display_name, enabled, must_change_password, last_login_at, last_login_ip, created_at, updated_at` | `username` 唯一；存密码哈希 |
| `sys_role` | `id, code, name, description, builtin, all_nodes, created_at` | `code` 唯一；`all_nodes` 表示该角色的节点范围 |
| `sys_permission` | `id, code, name, category, sort` | `code` 唯一；权限在迁移中定义 |
| `sys_user_role` | `user_id, role_id` | 联合主键；`role_id` 索引 |
| `sys_role_permission` | `role_id, permission_id` | 联合主键 |
| `sys_role_node_group` | `role_id, group_id` | 联合主键；角色授权到分组，不是直接到节点 |
| `sys_setting` | `setting_key, setting_value, updated_at` | `setting_key` 主键；值以字符串保存，未覆盖时用 `Setting` 枚举默认值 |

内置角色为 SUPER_ADMIN、OPS_ADMIN、READ_ONLY。用户通过角色集合获取功能权限与节点范围，后端以 `NodeAccessService` 校验。初始管理员由 `AdminInitializer` 创建，不在 SQL 中写固定密码。

关系路径：`sys_user → sys_user_role → sys_role → sys_role_permission → sys_permission`；节点范围路径：`sys_role → sys_role_node_group → fs_node_group → fs_node_group_rel → fs_node`。这些箭头表示逻辑关系，非数据库外键。

## 指标和操作记录（3 张）

| 表 | 关键字段 | 约束与索引 / 说明 |
| --- | --- | --- |
| `fs_metric_sample` | `id, node_id, sample_time, online, channels, channels_max, calls, sps, sps_max, max_sessions, gateway_up, gateway_down, api_latency_ms, reconnects` | `(node_id, sample_time)` 和 `sample_time` 索引；无节点/分钟唯一约束 |
| `fs_operation_audit` | `id, user_id, username, client_ip, op_type, node_id, node_name, target, detail, success, result_msg, duration_ms, created_at` | 时间、用户、节点、操作类型索引；用户名/节点名保留历史快照，参数和结果截断脱敏 |
| `fs_command_history` | `id, user_id, username, node_id, node_name, command, mode, risk_level, status, duration_ms, job_uuid, result_summary, created_at` | 时间、用户、Job-UUID 索引；保存命令和结果摘要，非完整结果归档 |

`fs_metric_sample.sample_time` 为对齐分钟的 Unix 毫秒时间戳，区别于其他表的本地日期时间列。趋势查询以时间桶聚合，缺失值保持 null，不把缺采样解释为零。

| 指标 | 当前写入语义 |
| --- | --- |
| `channels` / `channels_max` | 分钟窗口 Channel 采样均值（取整）/ 最大值；在线但窗口缺采样时可回退到运行态快照 |
| `calls` | 窗口最后一次有效计数；必要时使用在线快照 |
| `sps` / `sps_max` | 窗口最后值 / 窗口采样最大值；缺采样时可使用在线快照 |
| `online` | 生成样本时命令连接在线状态 |
| `max_sessions` | 最新运行态中的最大会话配置 |
| `gateway_up` / `gateway_down` | 最新网关快照的正常/异常摘要；不将所有 NOREG 视为异常 |
| `api_latency_ms` | 网关执行延迟的平滑平均值，不是本分钟 p95 |
| `reconnects` | 与上次样本相比的重连计数增量，首次为 0 |

当前每个启用节点每分钟生成一条样本，正常情况下每天约 `节点数 × 1,440` 行。没有唯一约束或分布式采集去重，不应多实例并行采集同一批节点后假设样本唯一。

## SIP 终端测试（1 张）

`fs_sip_test_task` 存储以下字段组：

| 字段组 | 字段 | 用途 |
| --- | --- | --- |
| 身份与状态 | `id, request_id, test_type, phase, result, unconfirmed, result_msg` | `request_id` 唯一；phase 表示进展，result 为最终结果，result 为空表示尚未结束 |
| 操作者与节点 | `user_id, username, node_id, node_name` | 发起人和节点快照，异步审计保留归属 |
| 终端定位 | `a_profile, a_user, a_contact, a_call_id` 与相应 `b_*` | 精确 Contact 定位；B 端仅用于桥接 |
| 测试参数 | `audio, loops, played_count, ring_timeout_a, ring_timeout_b, max_duration_sec, caller_id_name, caller_id_number` | 音频、播放计数、振铃与总时长约束 |
| 跟踪标识 | `uuid_a, uuid_b, job_uuid` | 预分配 Channel UUID，关联后台命令和事件 |
| 进展与原因 | `a_answered_at, b_answered_at, bridged_at, a_hangup_cause, b_hangup_cause, a_detail, b_detail, cancel_requested` | 接听/桥接时间、挂断详情、取消请求 |
| 时间 | `started_at, ended_at, duration_ms, updated_at` | 查询、耗时与保留清理 |

索引为 `(node_id, started_at)`、`started_at`、`uuid_a`，另有唯一 `request_id`。重启时读取 `result IS NULL` 的任务，先标记待确认再按 UUID 核验，不重拨。`phase` 不是结束标志；终态枚举和完整流程见 [关键设计](design.md)。

## 命令模板（1 张）

`fs_command_template`：`id, name, category, description, command_template, params, example, bgapi_suggested, enabled, created_by, created_by_name, created_at, updated_by_name, updated_at`。`name` 唯一；`params` 为参数定义 JSON（名称、标签、类型、是否必填、说明）。模板只是命令文本，风险在执行时按渲染结果判定，表中不保存风险等级。

## 运维任务（2 张）

| 表 | 关键字段 | 约束与索引 / 说明 |
| --- | --- | --- |
| `fs_ops_task` | `id, request_id, op_type, title, command, risk_level, status, status_note, cancel_requested, stop_on_failure, total_count, success_count, failed_count, cancelled_count, max_concurrency, timeout_sec, user_id, username, client_ip, created_at, started_at, finished_at, updated_at` | `request_id` 唯一（幂等）；`created_at`、`(user_id, created_at)`、`(status, created_at)`、`finished_at` 索引；`command` 为脱敏后的命令 |
| `fs_ops_task_item` | `id, task_id, node_id, node_name, seq, status, result_type, result_summary, result_text, truncated, error_msg, command_count, started_at, finished_at, duration_ms, updated_at` | `(task_id, seq)`、`(node_id, task_id)` 索引；`result_text` 为 H2 CLOB / MySQL MEDIUMTEXT，超出 `task.maxResultChars` 截断并标记 |

任务状态：PENDING / RUNNING / SUCCESS / PARTIAL / FAILED / TIMEOUT / CANCELLED；任务项状态另有 UNKNOWN（平台重启时已下发、结果无法确认）。没有外键，删除任务时先删任务项。

## SIP Trace（1 张）

`fs_sip_trace_session` 只记录会话与 siptrace 开关归属，SIP 报文不入库：

| 字段组 | 字段 | 用途 |
| --- | --- | --- |
| 身份与范围 | `id, request_id, node_id, node_name, profile, mode, status` | `request_id` 唯一；`mode` 为 MANAGED / CAPTURE_ONLY；`status` 为 ACTIVE / ENDED / FAILED |
| 开关归属 | `turned_on, off_status, off_attempts, off_error, off_at` | 是否由本会话下发 on；结束后的关闭责任 NOT_OWNER / PENDING / DONE / FAILED / ABANDONED |
| 操作者与时间 | `user_id, username, started_at, lease_until, max_until, ended_at, end_reason, stopped_by, updated_at` | 租约、最长时长与结束原因 |
| 统计 | `captured_count, dropped_count` | 结束时写入的捕获 / 丢弃数 |

索引为 `(node_id, profile, status)`、`off_status`、`started_at`、`ended_at`。平台启动与节点重连时按 `off_status = PENDING`（重连时含 FAILED）补发关闭。

## 告警（3 张）

| 表 | 关键字段 | 约束与索引 / 说明 |
| --- | --- | --- |
| `fs_alarm_rule` | `id, name, alarm_type, severity, enabled, builtin, scope_type, scope_id, threshold_value, threshold_mode, recovery_value, duration_sec, recovery_sec, cooldown_min, params, description, created_by_name, created_at, updated_by_name, updated_at` | `name` 唯一；`scope_type` 为 ALL / GROUP / NODE；`params` JSON 目前只有 `objects`（限定的网关 / Profile）；V8 预置 9 条规则（6 条启用、3 条阈值样例停用） |
| `fs_alarm_record` | `id, active_key, rule_id, rule_name, alarm_type, severity, node_id, node_name, object_key, status, message, trigger_value, last_value, occurrence, pending_since, fired_at, last_seen_at, resolved_at, resolve_reason, duration_sec, acked, acked_by, acked_at, ack_comment` | `active_key` 可空唯一（告警中为 规则\|节点\|对象，恢复后置空）；`(status, fired_at)`、`(node_id, fired_at)`、`fired_at`、`resolved_at`、`(rule_id, node_id, object_key, resolved_at)` 索引；规则名、节点名为触发时快照 |
| `fs_alarm_maintenance` | `id, node_id, node_name, reason, starts_at, ends_at, ended_early_at, created_by, created_at` | `(node_id, ends_at)`、`ends_at` 索引；提前结束记录 `ended_early_at` |

告警引擎与“确认”操作都用 UpdateWrapper 只更新各自的列，避免互相覆盖。删除规则不删除历史记录；节点删除后其告警记录按快照保留。

## 保留、清理与演进

| 数据 | 默认保留 | 配置键 |
| --- | --- | --- |
| 审计 | 90 天 | `retention.auditDays` |
| 命令历史 | 90 天 | `retention.commandHistoryDays` |
| 监控指标 | 7 天 | `retention.metricDays` |
| 连接状态记录 | 30 天 | `retention.connLogDays` |
| 已结束终端测试 | 90 天 | `retention.sipTestDays` |
| 已结束运维任务（含任务项） | 30 天 | `retention.taskDays` |
| 已恢复告警、已结束维护窗口 | 30 天 | `retention.alarmDays` |
| 已结束且关闭责任已了结的 SIP Trace 会话 | 30 天 | `retention.sipTraceDays` |
| 节点/用户/角色/设置等配置 | 长期，显式维护 | 无自动历史清理 |

[RetentionService](../src/main/java/io/github/xxd763795151/fsconsole/retention/RetentionService.java) 默认在服务器本地时间 3 点的随机固定分钟执行，每批 1,000 条、批间暂停 200 毫秒、单次最多 10 分钟。通过主键分批删除，记录报告和审计；终端测试仅清理 `result IS NOT NULL` 且开始时间超过保留期限的任务；运维任务只清理 PENDING / RUNNING 以外、`finished_at` 超期的任务，并先删除其任务项；告警只清理 RESOLVED 且 `resolved_at` 超期的记录，维护窗口按 `ends_at`；SIP Trace 会话不清理 ACTIVE 以及 `off_status` 为 PENDING / FAILED（平台开启的跟踪可能仍未关闭）的记录。清理设置不控制应用日志及审计回退文件，文件轮转见 `logback-spring.xml`。

新增表或字段时为 H2/MySQL 同时添加对应 Flyway 增量版本，检查实体、Mapper、索引和保留逻辑。不要修改已发布迁移，不把数据库切换描述成自动数据迁移。V4–V8 在本分支新增、尚未发布；一旦发布，后续变更同样只能追加新版本。
