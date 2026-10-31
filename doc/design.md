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
| 通话追踪事件 | Channel 生命周期事件（不含 DTMF 与高频事件） | 首个追踪会话建立，带哨兵过滤，按会话登记过滤条件；无会话 30 秒后释放，见第 10 节 |
| SIP Trace 日志 | DEBUG 级别日志中的 siptrace 输出 | 首个 SIP Trace 会话建立，节点上所有会话共享；无进行中会话 15 秒后释放，见第 11 节 |
| 连接探测 | TCP/认证/API/版本/状态测试 | 短生命周期，不自动重连 |

常驻连接指数退避重连（倍率 2、抖动 20%，默认最大间隔 60 秒），断线命令快速失败，认证/ACL 拒绝作为明确状态呈现。应用启动按节点错峰连接；会话重建以 generation 忽略旧客户端回调。节点连接状态变化记录在 `fs_node_conn_log`。

因此单个节点最多同时有 6 条 ESL 连接，其中 4 条按需建立。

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

能力探测查询版本和模块（含 API 名称，见第 7 节），Sofia 不可用时跳过相关采集。网关事件触发缓存失效与合并补采；运行态操作后可通过 `requestResync` 请求合并补采，批量刷新等需要等待结果的场景使用 `refreshNow`（复用在途执行，不重叠）。`NodeRuntimeCache` 提供快照及时间信息；工作台、节点列表读取快照。运行态缓存和网关的命令结果缓存用途不同。

[MetricWriter](../src/main/java/io/github/xxd763795151/fsconsole/collector/MetricWriter.java) 在内存聚合，每分钟第 5 秒为每个启用节点生成上一分钟的样本。默认队列容量 10,000，每 10 秒最多写入 500 条；满队列淘汰旧样本并计数。写库失败将批次重新放回有界队列，退避暂停写入，最长 300 秒，不阻塞审计通道。

当前数据库降级主要限制监控写入，不表示所有 ESL 采集会自动停止。若扩展采集或写入能力，应继续控制非必要负载。指标平均值、最大值及缺失语义见 [数据库说明](database.md)。

## 4. 查询与操作安全

服务端职责链是：Spring Security / 方法权限 → `NodeAccessService` 节点范围 → 业务参数校验 → `CommandAuthorizer` 确认 → 网关执行 → 业务审计。网关只调度，不自动校验用户身份或生成审计。

[CommandPolicy](../src/main/java/io/github/xxd763795151/fsconsole/esl/CommandPolicy.java) 识别 READ、CHANGE、HIGH、FORBIDDEN；未知命令按 HIGH，原始命令需 `command:execute`，已映射的通话/模块命令还需对应功能权限，高风险另需 `command:dangerous`。可执行 Shell、脚本、嵌套 API、展开表达式或控制字符的命令被拒绝。

CHANGE/HIGH 缺少确认时返回 HTTP 428、业务码 4280 及目标/风险说明；前端展示确认框，再携带 `confirmed=true` 提交。可视化接口自行检查功能权限并复用确认逻辑；V1.5 的运行态操作改为拼出实际命令后经 `CommandAuthorizer.authorizeOperation` 授权（见第 7 节），预览接口 `/api/console/classify` 与执行使用同一判定（含关键模块保护）。修改变量使用白名单，ESL 凭据 AES-GCM 加密，输出和审计经 `MaskUtils` 脱敏。

完整 Channel 列表按需查询、短缓存；SIP Call-ID 查询限制为单节点并读取 detailed_channels。搜索和界面分页不能降低 FreeSWITCH 原始全量响应大小。网关使用节点 + Profile + 名称定位，`NOREG` 不直接视为异常。

[AuditService](../src/main/java/io/github/xxd763795151/fsconsole/system/audit/AuditService.java) 同步写库，与监控队列分离；失败写入 `logs/audit-fallback.log`。这是回退留痕，不具备自动回灌，也不能在数据库和文件系统同时故障时承诺审计绝不丢失。

## 5. bgapi 与实时日志

[ConsoleService](../src/main/java/io/github/xxd763795151/fsconsole/console/ConsoleService.java) 保存 bgapi 的 Job-UUID 与内存任务状态，处理完成事件先于任务登记的竞争，并更新命令历史摘要。提交 `+OK` 仅表示接受任务；最终以 `BACKGROUND_JOB` 的结果判断 SUCCESS/FAILED，等待超时标记 TIMEOUT（默认等待 5 分钟）。完整结果在内存中，命令历史落库（命令历史可按 API / BGAPI 模式筛选）。持久化的批量任务中心是独立功能，见第 9 节。

[LogHub](../src/main/java/io/github/xxd763795151/fsconsole/log/LogHub.java) 按节点共享日志连接，按查看者过滤级别/关键字。默认每节点缓冲 2,000 行、输出限速 500 行/秒、单次查看 30 分钟自动停止，每 200 毫秒批量推送。慢客户端和上游过载有丢弃/断开保护，并展示丢弃量；订阅解除、客户端断开或节点变更会释放相关资源。导出的是当前已采集内容，不是节点历史日志文件。

## 6. SIP 终端测试

[SipTestService](../src/main/java/io/github/xxd763795151/fsconsole/siptest/SipTestService.java) 在开始前重新读取注册信息，以节点、Profile、用户、Call-ID、Contact 定位具体终端。放音只拨所选 Contact；桥接只允许同节点两个终端，先呼叫 A，A 接听后再呼叫 B。HTTP 音频需要已探测到 `mod_http_cache`，本地音频路径由 FreeSWITCH 读取。

- `request_id` 唯一约束支持重复提交返回已有任务；并发检查和登记置于同一临界区，默认每节点 2 个、全局 10 个测试。
- 请求默认振铃超时 30 秒、最大时长 300 秒；系统允许的默认上限分别为 60 秒、600 秒，最大播放次数 100。
- 任务先持久化并生成通话 UUID，注册事件过滤后再提交命令。FreeSWITCH 侧 `sched_hangup` 约束最大时长，平台 watchdog 每 5 秒检查并作为补充保护。
- [SipTestTracker](../src/main/java/io/github/xxd763795151/fsconsole/siptest/SipTestTracker.java) 维护阶段、最终结果与待确认标记。`SUBMITTED`、`ANSWERED_A`、`PLAYING`、`BRIDGED` 等阶段表示已到达的进展，终态另存为 COMPLETED / INTERRUPTED / CANCELLED / TIMEOUT / FAILED / UNKNOWN；结束后保留最后阶段。
- ESL 断线、测试事件丢失或平台重启后标记待确认；节点在线后按 UUID 核验，恢复跟踪或以 UNKNOWN 结束，不自动再次发起呼叫。
- 测试任务持久化于 `fs_sip_test_task`，运行跟踪仍在内存。单实例幂等和并发保护不能直接推广为分布式保证。

以上任务、事件与恢复能力仅用于终端测试；通用的通话追踪与批量任务中心是独立实现，分别见第 10、9 节。

## 7. 运行态控制与能力探测

[SipControlService](../src/main/java/io/github/xxd763795151/fsconsole/sip/SipControlService.java) 与 [ModuleService](../src/main/java/io/github/xxd763795151/fsconsole/module/ModuleService.java) 先拼出实际下发的命令，再调用 `CommandAuthorizer.authorizeOperation` 按与控制台相同的分级授权（不要求 `command:execute`，高风险仍需 `command:dangerous`），因此可视化按钮与原始命令不会互相绕过或漂移。

| 命令 | 风险 / 映射权限 |
| --- | --- |
| `sofia profile P start` / `rescan` / `watchdog` | CHANGE，`profile:control` |
| `sofia profile P stop` / `restart` | HIGH，`profile:control` |
| `sofia profile P register` / `unregister` / `killgw` / `startgw <网关>` | CHANGE，`gateway:control`；目标缺省、`all`、`_all_` 为 HIGH |
| `sofia profile P flush_inbound_reg` / `check_sync <目标>` | CHANGE，`registration:control`；无目标或带 `reboot` 为 HIGH |
| `sofia profile P siptrace|capture`、`sofia global siptrace|capture|debug`、`sofia loglevel|tracelevel` | CHANGE，`trace:control` |
| `sofia global standby` 及未登记的 sofia 子命令 | HIGH |
| `unload` / `reload <受保护模块>` | FORBIDDEN：`mod_event_socket`、`mod_commands` 始终受保护，另加设置 `module.protected`（默认 `mod_sofia,mod_dptools`）；名称规范化（大小写、路径、`.so` / `.dll`），`-f` 不能绕过 |

- FreeSWITCH 按名称全局查找网关，网关操作前强制新鲜查询 `sofia xmlstatus gateway <name>` 核对所属 Profile；`all` / `_all_` 不能作为网关名。
- 停止的 Profile 不出现在 `sofia xmlstatus`，`NodeRuntime` 在内存中记录曾运行的 Profile 供启动选择（节点删除时清除，平台重启后为空）。
- 清理注册前重新查询并确认目标注册仍存在；含 `@` 的 Call-ID 会被 FreeSWITCH 按 user@host 解释，只能选择“清理该用户在此 Profile 的全部注册”。
- 操作返回只代表 FreeSWITCH 已接受命令；成功后使相关缓存失效并请求补采，最终状态以补采结果为准。模块操作后重新探测能力。操作等待超时默认 60 秒（`control.opTimeoutSec`）。

能力探测不新增命令：连接就绪时执行的 `show modules as json` 已含 `type=api` 行，[CapabilityService](../src/main/java/io/github/xxd763795151/fsconsole/collector/CapabilityService.java) 据此给出 SUPPORTED / UNSUPPORTED / UNKNOWN；未探测、探测失败或结果被截断为 UNKNOWN。UNSUPPORTED 时相关操作直接拒绝，UNKNOWN 时放行并由实际执行结果判断。手动重新探测每节点每分钟最多一次。

两处 V1.0 缺陷已修正：网关状态事件的 `Status` 是最近一次注册请求的 SIP 响应码，运行态网关状态改用 `Ping-Status`，响应码与原因记入每节点最多 200 条的网关事件环；`CollectorScheduler` 的合并补采在上次已执行或正在执行时不再丢失（运行中设置 rerun 标记，完成后再执行一次，仍不重叠）。

## 8. 可管理命令模板

[CommandTemplateService](../src/main/java/io/github/xxd763795151/fsconsole/console/CommandTemplateService.java) 管理带 `${name}` 参数的命令模板，与内置 `CommandCatalog` 共用 [TemplateRenderer](../src/main/java/io/github/xxd763795151/fsconsole/console/TemplateRenderer.java)：首个词必须是字面量命令名（不能由参数决定执行哪个命令）、占位符必须已定义、参数按类型校验、除占位符外不得含展开表达式或控制字符，保存时拒绝预估为禁止执行的命令。执行一律经 `ConsoleService.execute`，风险按实际渲染结果判定，模板本身不决定风险、不能放宽权限。查看与预览需要 `command:execute` 或 `command:template`，执行需要 `command:execute`，维护需要 `command:template`。

## 9. 批量任务、任务中心与健康检查

[OpsTaskService](../src/main/java/io/github/xxd763795151/fsconsole/task/OpsTaskService.java) 在创建时完成全部授权与确认：需要 `task:execute` 与操作类型对应的功能权限；COMMAND / RELOADXML 按实际命令授权，状态变更另需 `task:change`，COMMAND 还需原始命令权限；批量命令只用 api，不接受 bgapi。`request_id` 唯一约束保证重复提交返回已有任务。

[OpsTaskExecutor](../src/main/java/io/github/xxd763795151/fsconsole/task/OpsTaskExecutor.java) 在单实例内存中调度：

| 参数 | 默认值 |
| --- | --- |
| `task.maxConcurrentNodes` / `task.maxNodesPerTask` / `task.maxActiveTasks` | 5 / 100 / 20 |
| `task.itemTimeoutSec` / `task.timeoutSec` | 30 / 600 秒 |
| `task.maxResultChars` | 64,000 字符（超出截断并标记） |

- 同一节点同一时间只执行一个批量任务项；命令以采集优先级经调度中心下发，不抢占交互请求。
- 每项下发前先同步写库置为 RUNNING，写库失败则不下发；高风险命令强制逐节点串行、失败即停。
- 取消只影响未下发的节点，已下发的命令不能撤回；本地等待超时记为 TIMEOUT（远端可能仍在执行）。
- 平台启动时把 RUNNING 项记为 UNKNOWN、PENDING 项记为未下发 CANCELLED，任务以“平台重启导致中断”结束，绝不重放；完成结果以发起人身份写审计。
- 任务列表按节点范围过滤：只显示涉及可访问节点或自己创建的任务，详情隐藏不可访问节点的结果。

健康检查（[HealthCheckService](../src/main/java/io/github/xxd763795151/fsconsole/diagnose/HealthCheckService.java)）作为单节点 HEALTH_CHECK 任务记录在任务中心。检查项为 ESL 连接、运行状态、会话容量、SPS、Sofia 模块、关键模块（`diagnose.keyModules`）、Profile、网关、后台采集、ESL 命令耗时与错误率；多数读取运行态缓存，只对状态、模块（缓存缺失时）、Profile、网关做少量新鲜只读查询。每项给出结果、耗时、说明、原因与建议，受 `DiagnoseBudget`（默认 8 条命令、30 秒、200,000 字符）与 `DiagnoseLimiter`（单节点同时只执行一个诊断，其余立即拒绝）约束；预算耗尽的项标记为未完成。

## 10. 通话追踪与诊断

[ChannelTraceService](../src/main/java/io/github/xxd763795151/fsconsole/trace/ChannelTraceService.java) 为节点按需建立一条追踪事件连接（多个会话共享），订阅 CHANNEL_CREATE / PROGRESS / PROGRESS_MEDIA / ANSWER / BRIDGE / UNBRIDGE / HOLD / UNHOLD / HANGUP / HANGUP_COMPLETE / DESTROY；不订阅 DTMF（可能含 PIN）及 CHANNEL_STATE、CALLSTATE、EXECUTE 等高频事件。

- 连接始终保留哨兵过滤，只接收会话登记的过滤条件（`Unique-ID`、`Channel-Call-UUID`、`Caller-Caller-ID-Number`、`Caller-Destination-Number`）；过滤值跨会话引用计数，连接未就绪时失败的过滤在就绪后补发。
- ESL 过滤为 OR 且值中 `+`、`-`、`/` 有特殊含义，号码限制为 `^[0-9*#]{1,32}$`；同时填写主被叫时由平台复核 AND 条件。
- 匹配到的 Channel 被跟随（追加其 UUID 过滤，桥接时跟随 `Other-Leg-Unique-ID`）；跟随数达到上限后不再记录新呼叫。按 UUID 追踪只能追踪仍在进行的通话，各条腿均销毁后会话自动结束。
- 事件只保留白名单前缀的头，密码类变量脱敏，单事件字符数受限；会话限时、事件数有上限，只在内存保存，结束后保留 30 分钟。连接中断或积压丢弃时标记不完整并说明。

| 参数 | 默认值 |
| --- | --- |
| 单节点 / 全局同时追踪 | 5 / 20 |
| 默认 / 最长追踪时长 | 10 / 60 分钟 |
| 单会话事件数 / 跟随 Channel 数 / 单事件字符数 | 2,000 / 50 / 16,000 |

通话诊断（[CallDiagnoseService](../src/main/java/io/github/xxd763795151/fsconsole/diagnose/CallDiagnoseService.java)）对进行中的 Channel 执行 `uuid_dump`，展示状态、SIP / Codec / 媒体变量与关联 Channel。RTP 统计与挂断原因通常只在挂断事件中提供：只有通话进行时开启了追踪、平台采集到 HANGUP_COMPLETE，诊断才能展示这些信息；平台不能查询追踪开始前的历史事件。网关诊断（[GatewayDiagnoseService](../src/main/java/io/github/xxd763795151/fsconsole/diagnose/GatewayDiagnoseService.java)）给出存在性、状态、所属 Profile 与 Profile 运行态、网关事件环中的最近变化与失败响应码；NOREG 不判为故障。

## 11. SIP Trace

[SipTraceService](../src/main/java/io/github/xxd763795151/fsconsole/trace/SipTraceService.java) 按 节点 + Profile 管理 siptrace 开关的归属，[SipTraceCapture](../src/main/java/io/github/xxd763795151/fsconsole/trace/SipTraceCapture.java) 为节点建立一条 DEBUG 级别日志连接（节点上所有会话共享），[SipTraceParser](../src/main/java/io/github/xxd763795151/fsconsole/trace/SipTraceParser.java) 解析输出。

- **托管模式**：同一 节点 + Profile 的托管会话共享一次开启（引用计数）。第一个会话需二次确认，先持久化会话再下发 `sofia profile P siptrace on`；后续会话直接加入、不重复下发。最后一个托管会话结束时下发 off；先结束的会话记为 NOT_OWNER。
- **仅捕获模式**：用户声明 siptrace 已在平台外开启，平台不下发开关、结束时也不关闭；与托管模式在同一 节点 + Profile 互斥。FreeSWITCH 没有只读命令可查询 siptrace 状态，若平台外已开启却选择托管，结束时平台会将其关闭，页面对此有提示。
- **租约**：默认 5 分钟，页面打开期间每分钟续期；租约到期（页面关闭）或达到单会话最长 60 分钟时自动结束。
- **关闭归属**：关闭失败或节点离线记为 PENDING，后台每 15 秒检查一次，失败后按 1、2、4、8 分钟退避重试，累计 5 次失败为 FAILED（可在页面人工补发，需确认）；节点重新连接时对 PENDING / FAILED 立即再试，并对进行中的托管会话补发 on（FreeSWITCH 可能已重启）。开启命令本地等待失败时按“可能已开启”安排补发关闭。返回 `Invalid Profile` 视为跟踪已随 Profile 结束。
- **重启与停机**：平台启动时结束所有遗留的进行中会话，每个托管 Profile 留一条 PENDING，节点在线后补发 off，不重新开启；正常停机时在 5 秒预算内尝试关闭，未完成的留待下次启动。节点删除时待关闭记录记为 ABANDONED。
- **解析**：DEBUG 订阅连接同时收到所有 DEBUG 及以上日志，只解析 `Text-Channel` 为 1（`SWITCH_CHANNEL_LOG_CLEAN`，mod_sofia 写出 siptrace 的通道）的日志事件，会话 / 普通日志整条忽略：这类多行日志（如 DEBUG 级别的 `Remote SDP`）只有首行带日志前缀，续行按行无法与报文正文区分，还可能插在分片输出的一行中间；缺少或无法识别通道时退回下述按行过滤。先按换行重组再逐行处理，兼容带 3 个空格缩进与首尾分隔行的分片输出，以及无缩进、无尾部分隔行的整块输出；DEBUG 是 ESL 订阅级别，报文日志本身也可能标记为 CONSOLE。通过 SIP 请求 / 响应起始行识别正文并忽略可识别的普通日志；`Content-Length: 0`（含紧凑头 `l: 0`）在头部结束空行到达时即可完成。有正文且无尾分隔行时，在下一条跟踪头行或空闲超过 2 秒时核对 UTF-8 字节长度，兼容日志中 CRLF 转 LF 和末行补换行；长度缺失、无效、冲突或不符时不能据此判为完整。带尾分隔行且没有 Content-Length 的旧格式仍按分隔行定界；缺少 SIP 起始行、已知长度未收齐、日志被丢弃或连接中断时标记不完整。支持紧凑头（`i:`、`v:`、`f:`、`t:`、`m:` 等）、IPv6 与 udp / tcp / tls / ws / wss。
- **Profile 推断**：跟踪输出只含对端地址、不含 Profile。按消息中出现的本端地址（请求 URI、最上面的 Via、Contact，与 Profile 的 IP:端口比较）推断，其次沿用同一 Call-ID 已推断的 Profile，再次在节点只追踪一个 Profile 时归于该 Profile；无法推断的消息在所有该节点会话中显示为“未知”。
- **消息展示**：默认保留表格，可在“消息”页切换为信令时序图，并全屏查看。时序图一次展示一个明确的 Call-ID，沿用关键字过滤并提示仅显示匹配消息；按捕获序号排列，每条请求、响应和重传独立展示。参与方为 FreeSWITCH 节点及按传输协议、对端 IP 和端口区分的对端；本端地址未知，不从 SIP 头字段推测真实本端地址。点击箭头或摘要在右侧查看已脱敏正文、复制及不完整 / 截断提示；新增消息不抢占选择或自动滚动。图区只绘制可见行，支持独立滚动、窄屏上下排列；全屏前后共享选中消息和提示。
- **页面数据边界**：表格与时序图共用消息游标轮询，每次最多读取 500 条、页面最多保留最近 2,000 条已加载消息；已结束会话存在后续页时继续按轮询节奏读取，导出仅包含当前显示结果。切换展示方式不重新采集、不增加 ESL 命令；切换会话或提交筛选时重置游标与选择，丢弃过期查询响应，同一时间只保留一条消息请求在途。超过缓冲或页面上限、日志缺失及关键字过滤均明确提示，不能据此将时序图描述为完整抓包或完整呼叫拓扑。
- **负载与脱敏**：同时开启 SIP Trace 的节点最多 2 个、单节点会话最多 5 个；每节点缓存 3,000 条、单条 8,000 字符、捕获速率 200 条 / 秒，超限丢弃并计数。`Authorization` / `Proxy-Authorization` 与 SDP `a=crypto ... inline:` 密钥脱敏，号码脱敏沿用实时日志设置。报文只在内存保留，会话结束后 30 分钟释放。
- **核心日志级别**：平台不自动探测或修改，实时日志和 SIP Trace 提示级别未知；SIP Trace 状态接口保留 `coreLogLevel` / `coreLogLevelNum` / `coreLevelOk` 字段并返回 null。无参数的 `fsctl loglevel` 在 FreeSWITCH 1.10.12 等版本会设置 `DISABLE(-1)`，不是只读查询，因此不再作为内置查询模板，有参数 / 无参数形式均按状态变更授权与确认。核心日志级别未允许 DEBUG 时可能收不到跟踪报文，需管理员评估负载后核对核心及 Sofia 跟踪级别。

## 12. 告警

[AlarmEngine](../src/main/java/io/github/xxd763795151/fsconsole/alarm/AlarmEngine.java) 每 `alarm.evalIntervalSec`（默认 15 秒）在单线程中评估启用的规则，只读取节点目录、连接状态、运行态快照与命令通道统计，不为告警下发 ESL 命令；评估和告警记录写库同在该线程，不阻塞 ESL 事件线程。

| 类型 | 条件（预置规则默认值） |
| --- | --- |
| 节点离线 | ESL 连接中 / 重连中 / 已断开（不含认证失败），持续 60 秒 |
| ESL 认证失败 | 认证失败或 ACL 拒绝，立即触发 |
| 状态查询失败 / 后台采集失败 | `status` 或各采集任务连续失败 ≥ 3 次，恢复为 0 次；采集失败按任务分别告警 |
| 网关异常 | 平台网关判定（注册失败 / 超时 / 过期或 ping DOWN，NOREG 正常），持续 120 秒，恢复持续 60 秒 |
| Profile 异常 | 状态非 RUNNING 或曾运行的 Profile 已不在运行，持续 60 秒 |
| Channel 数 / SPS / ESL 命令失败率（默认停用） | 百分比或绝对值阈值；恢复值低于阈值形成回差 |

- 状态机（[AlarmTrack](../src/main/java/io/github/xxd763795151/fsconsole/alarm/AlarmTrack.java)）：正常 → 待触发（条件持续满足持续时间）→ 告警中 → 恢复中（恢复条件持续满足恢复持续时间）→ 恢复。告警持续时间按业务时钟计算，数据新鲜度按系统时间判断（采集周期的 3 倍，有下限）。
- 数据缺失或过期（节点未连接、采集结果过期、样本不足）时不改变状态，不把“没有数据”当成恢复或异常。
- `active_key` 可空唯一约束保证同一 规则 + 节点 + 对象 只有一条活动告警；恢复后冷却期内再次触发时重新打开原记录（次数递增、确认清除）。规则停用 / 删除、节点删除 / 禁用或移出规则范围、对象消失（网关被删除等）时活动告警自动恢复并记录原因。
- 维护窗口（最长 7 天、最多提前 30 天）内不产生该节点的新告警，已有告警继续按条件恢复；确认只记录处理人与说明，不改变告警状态。平台启动时加载活动告警继续跟踪；写库失败时保留内存状态、下个周期重试，并通过摘要接口暴露评估错误。
- 规则范围为全部节点需要可访问全部节点，分组 / 节点范围需对该分组 / 节点有权限；预置规则可调整但不能删除。告警只在平台内展示，不对外推送通知（邮件、短信、Webhook 均未实现）。

## 13. V1.5 已知限制

- 自动化测试基于模拟 FreeSWITCH：siptrace 输出格式与 `tracelevel` 默认值、`Ping-Status` 取值、`startgw` 支持、B 腿 `Channel-Call-UUID` 继承、ESL 过滤前缀语义、load / unload 输出等需要在目标版本上核对。
- SIP Trace 的 Profile 归属为推断；同一节点多个 Profile 同时跟踪时消息混合，NAT 场景中本端外网地址可能无法匹配。
- 通话追踪、SIP Trace、告警状态与批量任务调度都在单实例内存中，平台重启后只按持久化记录做恢复（结束会话、补发关闭、标记结果未知），不恢复已采集的事件和报文。
- 告警没有外部通知渠道，不替代完整监控系统。
