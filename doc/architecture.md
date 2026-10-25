# 架构概览

## 运行形态

FreeSWITCH Console 是单实例 Spring Boot 应用，Vue 静态资源随可执行 JAR 部署。浏览器通过同源 HTTP API 和 WebSocket 与后端交互，后端通过 ESL 管理多个 FreeSWITCH 节点。平台不承载正式呼叫业务，也不需要在节点安装 Agent。

```mermaid
flowchart LR
    Browser[Vue 浏览器界面] --> HTTP[HTTP API /api]
    Browser <--> WS[WebSocket /ws]
    HTTP --> Security[认证、功能权限、节点范围]
    Security --> Services[业务服务与审计]
    Services --> Cache[运行态与命令缓存]
    Services --> Gateway[EslCommandGateway]
    Collector[CollectorScheduler] --> Gateway
    Gateway --> Connections[NodeConnectionManager]
    Connections <-->|ESL| FS[多个 FreeSWITCH 节点]
    Connections --> Events[基础事件 / 日志 / 测试事件 / 通话追踪 / SIP Trace]
    Events --> Cache
    Events --> WS
    Collector --> Metric[分钟聚合与批量写入]
    Metric --> DB[(H2 或 MySQL)]
    Services --> DB
    Cache --> Alarm[AlarmEngine 只读评估]
    Alarm --> DB
    Tasks[OpsTaskExecutor 批量任务] --> Gateway
    Tasks --> DB
```

图中为主要数据流。节点目录、连接、缓存、Session、bgapi 结果、活动测试 / 任务跟踪、通话追踪事件、SIP Trace 报文和告警状态机均有 JVM 内状态；数据库保存配置和必要历史（任务、SIP Trace 开关归属、告警记录等）。切换 MySQL 只切换存储，不自动获得多实例协调。

每个节点的 ESL 连接最多 6 条：命令、基础事件常驻；实时日志、终端测试 Channel 事件、通话追踪事件、SIP Trace（DEBUG 日志）按需建立，无使用者时释放。

## 技术选型

| 层次 | 当前选择 | 依据 |
| --- | --- | --- |
| 后端 | Java 21、Spring Boot 4.1.0；Web MVC、Security、WebSocket、虚拟线程 | [pom.xml](../pom.xml)、[application.yml](../src/main/resources/application.yml) |
| 数据 | MyBatis-Plus 3.5.17、HikariCP、Flyway；默认 H2，支持 MySQL profile | [迁移目录](../src/main/resources/db/migration) |
| ESL | `esl-client:2.0.0`，共享 Netty IO 和虚拟线程 worker | [EslResourcesConfig](../src/main/java/io/github/xxd763795151/fsconsole/esl/EslResourcesConfig.java) |
| 缓存 | Caffeine 命令/任务缓存及节点运行态内存缓存 | `EslCommandGateway`、`NodeRuntimeCache`、`ConsoleService` |
| 前端 | Vue 3、TypeScript、Element Plus、Pinia、Vue Router、Axios、ECharts、Vite | [package.json](../frontend/package.json) |
| 交付 | Maven 调用 npm 构建，复制 `frontend/dist` 到后端 `static` 并打包 | [pom.xml](../pom.xml) |

## 后端模块

以下包均位于 `src/main/java/io/github/xxd763795151/fsconsole/`。

| 包 | 职责与主要入口 |
| --- | --- |
| `node` | 节点/分组/标签配置，`NodeDirectory` 缓存目录，`NodeAccessService` 解析授权范围，`NodeService` 发布节点变更 |
| `esl` | 连接、重连、共享资源、命令调度、风险分类与确认、输出解析；业务命令入口 `EslCommandGateway` |
| `collector` | `CollectorScheduler` 低频采集（含 `requestResync` / `refreshNow` 补采），`NodeRuntimeCache` 运行态（含网关状态事件环、曾运行 Profile、API 名称），`CapabilityService` 能力三态，`MetricWriter` 聚合写入，`MetricQueryService` 查询指标 |
| `call` | Channel 列表、UUID 定位/详情、挂断/转接/保持/录音/变量操作 |
| `sip` / `module` | Profile、网关、注册、模块的查询和解析；`SipControlService` 与 `ModuleService` 提供运行态操作（按实际命令经 `CommandAuthorizer.authorizeOperation` 授权） |
| `siptest` | Contact 定位、放音/桥接测试命令构造、持久化任务、`SipTestTracker` 事件跟踪与恢复 |
| `console` | 内置 `CommandCatalog`、可管理模板 `CommandTemplateService`（共用 `TemplateRenderer`）、API/bgapi 执行、Job-UUID 跟踪和命令历史 |
| `task` | 批量运维任务：`OpsTaskService` 创建 / 授权 / 查询 / 取消，`OpsTaskExecutor` 内存调度、写库后下发、重启恢复，`OpsOperations` 各操作类型 |
| `diagnose` | `HealthCheckService`、`CallDiagnoseService`、`GatewayDiagnoseService`；`DiagnoseBudget` 单次预算、`DiagnoseLimiter` 单节点并发 1 |
| `trace` | `ChannelTraceService` 通话追踪（共享追踪事件连接、过滤引用计数）；`SipTraceService` / `SipTraceCapture` / `SipTraceParser` SIP Trace（开关归属、租约、DEBUG 日志捕获与解析） |
| `alarm` | `AlarmEngine` 周期评估（`AlarmConditions` 条件、`AlarmTrack` 状态机）、规则 / 记录 / 维护窗口服务与 `AlarmController` |
| `log` | `ConsoleWebSocketHandler` 会话、日志订阅；`LogHub` 共享日志连接、过滤、限速与推送 |
| `dashboard` / `monitor` | 运行概览与趋势；复用运行态缓存、连接统计及 `MetricQueryService` |
| `security` / `system` | 认证、用户角色、权限、设置、审计；凭据加密在 `config/CryptoService` |
| `retention` | 定时和手动保留清理；限批次、限时并记录结果 |
| `common` / `config` | 返回模型、异常、脱敏、参数校验，以及安全、SPA、WebSocket、数据库等配置 |

## 前端与接口约定

- [router/index.ts](../frontend/src/router/index.ts) 定义菜单与路由，`views/` 按业务分目录；终端测试位于 SIP 注册列表及测试抽屉。V1.5 页面：`/calls/trace` 通话追踪、`/sip/trace` SIP Trace、`/console/templates` 命令模板、`/tools/health|call|gateway` 诊断工具、`/tasks` 任务中心、`/monitor/alarms`、`/monitor/alarm-rules` 告警；路由元数据 `perm` 为任一权限、`permAll` 为必须同时具备的权限（仅用于展示）。
- 追踪事件、SIP 报文、任务进度与告警角标都使用 HTTP 轮询（追踪 / 报文约 1.5 秒、告警 30 秒），不扩展 WebSocket 协议；SIP Trace 页面打开期间每分钟为会话续期。
- `stores/auth.ts` 管理登录身份与权限，`stores/scope.ts` 管理查询范围。路由权限与 `v-perm` 负责界面展示，最终授权在后端。
- [api/http.ts](../frontend/src/api/http.ts) 统一 `/api` 请求及 CSRF 头，响应模型为 `code/message/data`；分页结果使用 `records/total/page/size`。未登录跳转登录页，首次改密使用业务码 4031，风险确认使用 HTTP 428 / 业务码 4280。
- [utils/ws.ts](../frontend/src/utils/ws.ts) 维护单例 `/ws` 连接，断开后退避重连并重发订阅；服务端检查 Session、`log:view` 和节点范围，断开后清理订阅。
- 多节点查询返回局部错误和截断信息；页面应保留“某节点失败”的语义，不把失败节点显示成真实零值。

## 关键数据流

1. **节点配置**：请求授权 → 校验与加密 → 写数据库 → 节点变更事件 → 更新目录/连接/采集/缓存。删除节点清理关系、连接和未下发命令，历史记录按保留规则保留。
2. **页面查询**：解析授权范围 → 读取运行态缓存或提交按需查询 → 网关合并相同请求、限制并发 → 解析、脱敏并返回。工作台和节点列表不直接触发新一轮 ESL 全量查询。
3. **状态变更**：功能与节点权限 → 参数验证/风险确认 → 网关执行 → 使缓存失效 → 写审计。网关不替调用者补齐授权或审计。
4. **监控**：错峰采集状态/计数/Sofia → 更新内存快照 → 每节点分钟聚合 → 有界队列 → 批量入库 → 时间桶趋势查询。
5. **异步测试**：核验 Contact/权限/并发 → 持久化任务与 UUID → 注册测试事件过滤 → bgapi 提交 → 事件推进阶段与终态 → 保存结果和审计；不以提交结果代替业务结果。
6. **批量任务**：授权（类型权限 + 命令授权，状态变更另需 `task:change`）→ 持久化任务与各节点项 → 执行器按并发槽位逐项“先写 RUNNING 再下发” → 汇总结果、以发起人身份审计；重启后 RUNNING 项记为结果未知、PENDING 项记为未下发。
7. **通话追踪**：校验号码 / UUID → 节点共享追踪连接登记过滤（引用计数）→ 匹配事件写入会话内存缓冲并跟随其他腿 → 前端按 `afterSeq` 轮询；会话结束释放过滤，无会话释放连接。
8. **SIP Trace**：托管模式首个会话确认后持久化会话再下发 `siptrace on` → DEBUG 日志连接解析报文 → 会话按序号区间与推断 Profile 读取 → 最后一个托管会话结束 / 租约到期下发 `siptrace off`；失败或离线记为待关闭，重连与重启后补发。
9. **告警**：单线程周期读取启用规则、节点目录与运行态快照 → 条件观测 → 状态机（待触发 / 告警中 / 恢复中）→ 写入或更新告警记录；数据缺失不改变状态。

## 当前边界

最低 FreeSWITCH 兼容版本、节点规模和高并发 Channel 容量尚无仓库内真实压测结论。能力探测依据已加载模块和 API 名称给出三态结果，不代表命令在该版本上的输出格式一致。现有自动化集成测试使用模拟 FreeSWITCH 和 H2，真实 MySQL、真实节点版本与业务影响（尤其 siptrace 输出格式与负载）需另行验证。
