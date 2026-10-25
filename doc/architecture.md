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
    Connections --> Events[基础事件 / 日志 / 测试事件]
    Events --> Cache
    Events --> WS
    Collector --> Metric[分钟聚合与批量写入]
    Metric --> DB[(H2 或 MySQL)]
    Services --> DB
```

图中为主要数据流。节点目录、连接、缓存、Session、bgapi 结果和活动测试跟踪均有 JVM 内状态；数据库保存配置和必要历史。切换 MySQL 只切换存储，不自动获得多实例协调。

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
| `collector` | `CollectorScheduler` 低频采集，`NodeRuntimeCache` 运行态，`MetricWriter` 聚合写入，`MetricQueryService` 查询指标 |
| `call` | Channel 列表、UUID 定位/详情、挂断/转接/保持/录音/变量操作 |
| `sip` / `module` | Profile、网关、注册、模块的查询和解析 |
| `siptest` | Contact 定位、放音/桥接测试命令构造、持久化任务、`SipTestTracker` 事件跟踪与恢复 |
| `console` | 内置 `CommandCatalog`、API/bgapi 执行、Job-UUID 跟踪和命令历史 |
| `log` | `ConsoleWebSocketHandler` 会话、日志订阅；`LogHub` 共享日志连接、过滤、限速与推送 |
| `dashboard` / `monitor` | 运行概览与趋势；复用运行态缓存、连接统计及 `MetricQueryService` |
| `security` / `system` | 认证、用户角色、权限、设置、审计；凭据加密在 `config/CryptoService` |
| `retention` | 定时和手动保留清理；限批次、限时并记录结果 |
| `common` / `config` | 返回模型、异常、脱敏、参数校验，以及安全、SPA、WebSocket、数据库等配置 |

## 前端与接口约定

- [router/index.ts](../frontend/src/router/index.ts) 定义菜单与路由，`views/` 按业务分目录；终端测试位于 SIP 注册列表及测试抽屉，没有独立通用任务中心。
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

## 当前边界

最低 FreeSWITCH 兼容版本、节点规模和高并发 Channel 容量尚无仓库内真实压测结论。基础探测目前覆盖版本和已加载模块；通用 API 能力矩阵尚未建立。现有自动化集成测试使用模拟 FreeSWITCH 和 H2，真实 MySQL、真实节点版本与业务影响需另行验证。
