# 关键设计说明

本文说明当前实现。文中的默认值来自 `Setting` 或相应类，调整后以运行配置为准；未实现规划不作为现有能力描述。

## 1. ESL 连接与生命周期

[EslClientFactory](../src/main/java/io/github/xxd763795151/fsconsole/esl/EslClientFactory.java) 统一创建客户端，[NodeConnectionManager](../src/main/java/io/github/xxd763795151/fsconsole/esl/NodeConnectionManager.java) 管理节点连接，所有客户端复用共享 `EslResources`。

| 连接 | 用途 | 生命周期 |
| --- | --- | --- |
| 命令 | API/bgapi；订阅 `BACKGROUND_JOB` | 启用节点常驻，由 `NodeSession` 管理 |
| 基础事件 | `HEARTBEAT`、`CUSTOM sofia::gateway_state` | 与节点会话关联；事件异常不直接等同于命令连接离线 |
| 日志 | ESL 日志流 | 首个查看者触发，同节点共享；无查看者释放 |
| 测试 Channel 事件 | 进展、接听、桥接、放音、挂断等测试事件 | 按需建立，先设哨兵过滤，再按测试 UUID 注册 Unique-ID 过滤；无活动测试 60 秒后释放 |
| 连接探测 | TCP/认证/API/版本/状态测试 | 短生命周期，不自动重连 |

常驻连接指数退避重连（倍率 2、抖动 20%，默认最大间隔 60 秒），断线命令快速失败，认证/ACL 拒绝作为明确状态呈现。应用启动按节点错峰连接；会话重建以 generation 忽略旧客户端回调。节点连接状态变化记录在 `fs_node_conn_log`。

通用 Channel 事件追踪和 SIP Trace 生命周期尚未实现，测试事件连接仅覆盖测试自身通话。

## 2. 命令调度、缓存和超时

[EslCommandGateway](../src/main/java/io/github/xxd763795151/fsconsole/esl/EslCommandGateway.java) 为每个节点维护独立队列，交互请求优先于后台采集，同时限制全局、单节点及重查询并发。单节点故障不会占用其他节点的队列；全局配额释放时会继续唤醒其他节点任务。

| 参数 | 默认值 |
| --- | --- |
| `dispatch.nodeConcurrency` | 2 |
| `dispatch.nodeHeavyConcurrency` | 1 |
| `dispatch.globalConcurrency` | 32 |
| `dispatch.nodeQueueCapacity` | 200 |
| `dispatch.maxResultChars` | 2,000,000 字符 |
| 新节点连接 / 命令超时 | 5,000 / 15,000 毫秒 |

超时预算包含排队时间。队列满返回 429；离线返回 503；排队或执行超时返回 504，并区分“未下发”和“本地停止等待，远端可能仍在执行”。这些限制不能被解读为可远程取消已经执行的命令。

带缓存键的 API 请求以“节点 + 请求键”合并在途执行并共享短期结果；强制刷新跳过缓存读取，但仍可合并在途请求。bgapi 不缓存或合并。Caffeine 命令缓存最多 20,000 项，状态变更及连接状态变化触发失效，节点删除取消未下发队列。

API 结果超过字符上限后标记截断。当前截断发生在收到 ESL 响应之后，不等于 FreeSWITCH 支持分页，也不是传输层大消息保护。Channel JSON 已截断时返回明确错误，避免将残缺数据当成完整列表。

## 3. 运行态采集与监控写入

[CollectorScheduler](../src/main/java/io/github/xxd763795151/fsconsole/collector/CollectorScheduler.java) 按“节点 + 任务”调度，稳定错峰偏移叠加抖动；同一任务不重叠，失败退避、成功后逐步恢复，离线暂停命令采集，重连后补采。

| 数据 | 默认采集周期 | 默认查询缓存 |
| --- | --- | --- |
| `status` | 30 秒 | 10 秒 |
| Channel/Call 计数 | 15 秒 | 5 秒 |
| Sofia Profile | 60 秒 | 20 秒 |
| Gateway | 60 秒 | 20 秒 |
| Channel 列表 | 按需 | 3 秒 |
| SIP 注册 | 按需 | 10 秒 |
| 模块列表 | 连接后能力探测及按需 | 60 秒 |

能力探测查询版本和模块，Sofia 不可用时跳过相关采集。网关事件触发缓存失效与合并补采。`NodeRuntimeCache` 提供快照及时间信息；工作台、节点列表读取快照。运行态缓存和网关的命令结果缓存用途不同。

[MetricWriter](../src/main/java/io/github/xxd763795151/fsconsole/collector/MetricWriter.java) 在内存聚合，每分钟第 5 秒为每个启用节点生成上一分钟的样本。默认队列容量 10,000，每 10 秒最多写入 500 条；满队列淘汰旧样本并计数。写库失败将批次重新放回有界队列，退避暂停写入，最长 300 秒，不阻塞审计通道。

当前数据库降级主要限制监控写入，不表示所有 ESL 采集会自动停止。若扩展采集或写入能力，应继续控制非必要负载。指标平均值、最大值及缺失语义见 [数据库说明](database.md)。

## 4. 查询与操作安全

服务端职责链是：Spring Security / 方法权限 → `NodeAccessService` 节点范围 → 业务参数校验 → `CommandAuthorizer` 确认 → 网关执行 → 业务审计。网关只调度，不自动校验用户身份或生成审计。

[CommandPolicy](../src/main/java/io/github/xxd763795151/fsconsole/esl/CommandPolicy.java) 识别 READ、CHANGE、HIGH、FORBIDDEN；未知命令按 HIGH，原始命令需 `command:execute`，已映射的通话/模块命令还需对应功能权限，高风险另需 `command:dangerous`。可执行 Shell、脚本、嵌套 API、展开表达式或控制字符的命令被拒绝。

CHANGE/HIGH 缺少确认时返回 HTTP 428、业务码 4280 及目标/风险说明；前端展示确认框，再携带 `confirmed=true` 提交。可视化接口自行检查功能权限并复用确认逻辑。修改变量使用白名单，ESL 凭据 AES-GCM 加密，输出和审计经 `MaskUtils` 脱敏。

完整 Channel 列表按需查询、短缓存；SIP Call-ID 查询限制为单节点并读取 detailed_channels。搜索和界面分页不能降低 FreeSWITCH 原始全量响应大小。网关使用节点 + Profile + 名称定位，`NOREG` 不直接视为异常。

[AuditService](../src/main/java/io/github/xxd763795151/fsconsole/system/audit/AuditService.java) 同步写库，与监控队列分离；失败写入 `logs/audit-fallback.log`。这是回退留痕，不具备自动回灌，也不能在数据库和文件系统同时故障时承诺审计绝不丢失。

## 5. bgapi 与实时日志

[ConsoleService](../src/main/java/io/github/xxd763795151/fsconsole/console/ConsoleService.java) 保存 bgapi 的 Job-UUID 与内存任务状态，处理完成事件先于任务登记的竞争，并更新命令历史摘要。提交 `+OK` 仅表示接受任务；最终以 `BACKGROUND_JOB` 的结果判断 SUCCESS/FAILED，等待超时标记 TIMEOUT（默认等待 5 分钟）。完整结果在内存中，命令历史落库；这不是持久化通用任务调度中心。

[LogHub](../src/main/java/io/github/xxd763795151/fsconsole/log/LogHub.java) 按节点共享日志连接，按查看者过滤级别/关键字。默认每节点缓冲 2,000 行、输出限速 500 行/秒、单次查看 30 分钟自动停止，每 200 毫秒批量推送。慢客户端和上游过载有丢弃/断开保护，并展示丢弃量；订阅解除、客户端断开或节点变更会释放相关资源。导出的是当前已采集内容，不是节点历史日志文件。

## 6. SIP 终端测试

[SipTestService](../src/main/java/io/github/xxd763795151/fsconsole/siptest/SipTestService.java) 在开始前重新读取注册信息，以节点、Profile、用户、Call-ID、Contact 定位具体终端。放音只拨所选 Contact；桥接只允许同节点两个终端，先呼叫 A，A 接听后再呼叫 B。HTTP 音频需要已探测到 `mod_http_cache`，本地音频路径由 FreeSWITCH 读取。

- `request_id` 唯一约束支持重复提交返回已有任务；并发检查和登记置于同一临界区，默认每节点 2 个、全局 10 个测试。
- 请求默认振铃超时 30 秒、最大时长 300 秒；系统允许的默认上限分别为 60 秒、600 秒，最大播放次数 100。
- 任务先持久化并生成通话 UUID，注册事件过滤后再提交命令。FreeSWITCH 侧 `sched_hangup` 约束最大时长，平台 watchdog 每 5 秒检查并作为补充保护。
- [SipTestTracker](../src/main/java/io/github/xxd763795151/fsconsole/siptest/SipTestTracker.java) 维护阶段、最终结果与待确认标记。`SUBMITTED`、`ANSWERED_A`、`PLAYING`、`BRIDGED` 等阶段表示已到达的进展，终态另存为 COMPLETED / INTERRUPTED / CANCELLED / TIMEOUT / FAILED / UNKNOWN；结束后保留最后阶段。
- ESL 断线、测试事件丢失或平台重启后标记待确认；节点在线后按 UUID 核验，恢复跟踪或以 UNKNOWN 结束，不自动再次发起呼叫。
- 测试任务持久化于 `fs_sip_test_task`，运行跟踪仍在内存。单实例幂等和并发保护不能直接推广为分布式保证。

以上任务、事件与恢复能力仅用于终端测试，后续通用追踪和批量任务中心需要独立设计其边界。
