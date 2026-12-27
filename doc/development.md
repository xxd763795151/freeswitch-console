# 开发、部署与验证

## 本地开发与构建

环境基线：JDK 21+、Maven 3.8+、Node.js 20+。构建以 [pom.xml](../pom.xml) 与 [frontend/package.json](../frontend/package.json) 为准。运行 Maven 的 JDK 必须是 21（`mvn -v` 显示的 Java version）：用较低版本的 JDK 运行时编译或测试 JVM 会失败，若 `target` 中残留其他 JDK 编译的类，可能出现 `class file version 65.0` 之类的错误，此时切换 `JAVA_HOME` 后执行 `mvn clean`。

```powershell
# 仓库根目录：只启动后端
mvn spring-boot:run "-Dskip.frontend=true"

# 另一个终端：前端开发服务
Set-Location frontend
npm install
npm run dev
```

后端默认 9031，前端默认 5173。Vite 代理 `/api` 和 `/ws` 到 `http://localhost:9031`，可用环境变量 `FSCONSOLE_BACKEND` 改变开发代理目标。

```powershell
# 仓库根目录：构建前后端一体 JAR 与可部署 ZIP 包（默认会调用 npm install 和 npm run build）
mvn package
java -jar target/freeswitch-console-1.0.0.jar

# 后端测试；前端检查单独在 frontend 目录运行 npm run build
mvn test "-Dskip.frontend=true"
```

`npm run build` 执行 `vue-tsc --noEmit` 和 Vite 构建。`-Dskip.frontend=true` 用于后端开发或检查；正式一体 JAR 需要包含前端构建产物，避免把跳过前端的包当成完整交付。`mvn package` 还会生成 `target/freeswitch-console-1.0.0.zip`，内含 `bin/`（`start.bat`、`start.sh`、`stop.sh`）、`config/`（外部配置文件）和 `lib/`（一体 JAR），解压后可直接执行对应脚本启停。

仓库根目录同时提供 [Dockerfile](../Dockerfile)、[.dockerignore](../.dockerignore) 与 [docker-compose.yml](../docker-compose.yml) 用于容器化构建与部署，以及 [.github/workflows/release.yml](../.github/workflows/release.yml) 用于 GitHub Release 自动发布，标准发布流程见下方章节。

## GitHub Release 自动发布

仓库已配置 [.github/workflows/release.yml](../.github/workflows/release.yml)，基于 GitHub 内置 `GITHUB_TOKEN` 运行，无需额外配置 Secrets。

### 触发方式与流程

1. 确认 [pom.xml](../pom.xml)（及 [frontend/package.json](../frontend/package.json)）中的版本号与目标发布版本一致（例如 `1.0.0`），并已提交推送到 `main`。
2. （可选）如需自定义该版本的发布说明，可在 `.github/release-notes/v<版本>.md` 编写正文；未提供该文件时，工作流会自动读取附注 Tag 说明及 GitHub 自动生成的变更记录，并统一附加产物说明与 `SHA256SUMS.txt`。
3. 创建并推送 `v*` 语义化版本 Tag（如 `v1.0.0` 或预发布 `v1.0.0-rc.1`）：

```bash
git tag -a v1.0.0 -m "Release v1.0.0"
git push origin v1.0.0
```

推送后工作流会自动校验 Tag 与 `pom.xml` 版本一致、在 Ubuntu Runner（JDK 21 + Node 20）上执行 `mvn -B -ntp clean package`（含前端构建与后端测试）、生成 `SHA256SUMS.txt`，并自动创建或更新对应的 GitHub Release，上传 `freeswitch-console-<版本>.zip`、`freeswitch-console-<版本>.jar` 与 `SHA256SUMS.txt`。也可在 GitHub Actions 页面通过 `workflow_dispatch` 指定已有 Tag 重新发布或覆盖附件。

## Docker 镜像构建与发布

镜像仓库为 `xiaodonggg/freeswitch-console`。[Dockerfile](../Dockerfile) 采用三阶段构建（Node 20 构建前端、Maven + JDK 21 构建含前端静态资源的一体 JAR、Temurin JRE 21 Alpine 运行），构建时跳过测试与 ZIP 打包；[.dockerignore](../.dockerignore) 会排除 `data/`、`logs/`、`target/`、`frontend/node_modules/`、`*.mv.db`、`secret.key` 等本地文件。

### 1. 发布前检查

1. 核对 [pom.xml](../pom.xml) 中的版本号（如 `1.0.0`）以及 [docker-compose.yml](../docker-compose.yml)、[README.md](../README.md) 中的版本/端口说明。
2. 确认代码已提交或工作区干净，并按改动范围跑完后端测试（`mvn test "-Dskip.frontend=true"`）与前端构建（`cd frontend && npm run build`）。
3. 确认 Docker 引擎已启动，并已登录目标仓库：

```bash
docker login
```

### 2. 单架构构建、核验与推送

```bash
# 1）在仓库根目录构建镜像（按实际版本替换 1.0.0）
docker build -t xiaodonggg/freeswitch-console:1.0.0 -t xiaodonggg/freeswitch-console:latest .

# 2）检查镜像内 /app/data 与 /app/logs 为空（未混入本地数据与 secret.key）
docker run --rm --entrypoint sh xiaodonggg/freeswitch-console:1.0.0 -c "ls -la /app/data /app/logs"

# 3）不挂本地 ./data 目录做空库冒烟启动，访问 http://localhost:9031 确认页面与登录正常
docker run --rm --name fsconsole-smoke -p 9031:9031 xiaodonggg/freeswitch-console:1.0.0
```

> 注意：不要在已有本地开发数据 `./data` 的仓库根目录直接用 `docker compose up -d` 当作“空库测试”，也不要让容器与宿主机本地 Java 进程同时读写同一个 H2 文件。

验证通过后（`Ctrl+C` 或 `docker stop fsconsole-smoke` 停掉临时容器），推送版本标签与 `latest`：

```bash
docker push xiaodonggg/freeswitch-console:1.0.0
docker push xiaodonggg/freeswitch-console:latest
```

### 3. 多架构构建与推送（可选，`linux/amd64` + `linux/arm64`）

如需同时支持 x86_64 与 ARM64 服务器，可使用 `buildx` 直接构建并推送多架构 manifest（先确保已完成步骤 2 的功能验证）：

```bash
# 首次使用若无支持多架构的 builder，先创建并初始化一次
docker buildx create --name fsconsole-builder --driver docker-container --use
docker buildx inspect --bootstrap

# 构建并推送双架构镜像
docker buildx build \
  --platform linux/amd64,linux/arm64 \
  -t xiaodonggg/freeswitch-console:1.0.0 \
  -t xiaodonggg/freeswitch-console:latest \
  --push .
```

### 4. 推送后核验与后续发版

- 在 Docker Hub 仓库标签页确认目标版本标签与 `latest` 已更新。
- 可新建一个**空目录**仅放入 [docker-compose.yml](../docker-compose.yml)，执行 `docker compose pull && docker compose up -d` 验证全新拉取与启动流程。
- 后续发版时将命令中的 `1.0.0` 替换为新版本号，并保持 `latest` 指向最新稳定版本。真实 FreeSWITCH 节点、外部 MySQL 与多架构容器环境仍需在目标部署环境独立验证。

## 配置来源

| 来源 | 内容与生效边界 |
| --- | --- |
| [application.yml](../src/main/resources/application.yml) | 服务端口、Session、H2、数据/日志目录、密钥、初始密码、ESL 底层配置 |
| [application-mysql.yml](../src/main/resources/application-mysql.yml) | MySQL 数据源与连接池，通过 `mysql` profile 启用 |
| [Setting.java](../src/main/java/io/github/xxd763795151/fsconsole/system/setting/Setting.java) + `sys_setting` | 在线运维参数、默认值、范围及生效方式：IMMEDIATE / RECONNECT / RESTART |
| [logback-spring.xml](../src/main/resources/logback-spring.xml) | 应用日志与独立审计回退日志及轮转 |

常用启动参数：`fsconsole.data-dir`（默认 `./data`）、`fsconsole.log-dir`（默认 `./logs`）、`fsconsole.security.secret-key`（Base64 32 字节）、`fsconsole.security.init-admin-password`（默认 `123456`）、`fsconsole.esl.job-timeout`（默认 5 分钟）、`fsconsole.esl.startup-stagger`（默认 300 毫秒）。

ESL 事件队列容量和重连最大间隔需重连生效，指标写入队列容量需重启生效，其他参数按 `Setting.apply` 处理。新节点默认超时不等于已经保存节点的超时会一并改变。

首次启动创建 `admin`：默认使用 `fsconsole.security.init-admin-password`（默认 `123456`），置空时随机生成并仅在创建时打印；首次登录强制改密。

MySQL 需先建立数据库并配置 `FSCONSOLE_DB_URL`、`FSCONSOLE_DB_USER`、`FSCONSOLE_DB_PASSWORD`，再使用：

```powershell
java -jar target/freeswitch-console-1.0.0.jar --spring.profiles.active=mysql
```

Flyway 负责建表及增量迁移。切换数据源不会搬迁 H2 中的数据；连接串和时区需匹配实际部署。清理任务使用服务器本地时间，跨环境应统一记录时区。

## 外部依赖与备份

- FreeSWITCH 需启用 ESL，配置密码并用 ACL 将端口访问限制到平台主机。平台不负责安装、升级或修改节点持久化配置。
- 音频/录音路径位于 FreeSWITCH 主机。终端测试 HTTP 音频需 `mod_http_cache`；目标版本、模块和音频格式应在真实节点验证。
- 默认密钥为空时生成 `data/secret.key`。数据库中的 ESL 凭据依赖同一密钥解密，备份数据库时同时安全备份对应密钥；外部配置密钥也须独立保存。
- H2 采用单实例文件库；简单一致的备份方式是停服务后备份数据文件和密钥。MySQL 使用数据库一致性备份；恢复后验证节点凭据与迁移版本。
- 审计写库失败记录在 `logs/audit-fallback.log`，没有自动回灌。按需要归档回退日志；应用日志、回退日志的轮转独立于数据库保留策略。

## 验证入口与实际边界

| 验证 | 现有入口 | 能说明什么 |
| --- | --- | --- |
| 命令安全与调度 | `CommandPolicyTest`、`EslCommandGatewayTest` | 风险分类、命令限制、合并缓存与调度行为 |
| 解析 | `ParsersTest` | 已覆盖格式的解析行为，不能替代真实版本矩阵 |
| 终端目标与拨号 | `ContactTargetTest`、`DialCommandsTest` | Contact 解析、参数约束和命令构造 |
| HTTP / WS / 核心流程 | [ConsoleIntegrationTest](../src/test/java/io/github/xxd763795151/fsconsole/ConsoleIntegrationTest.java) | 随机 Web 端口 + 临时 H2 + 模拟 FreeSWITCH 下的权限、节点、通话、bgapi、日志、趋势及终端测试 |
| V1.5 端到端 | [OpsIntegrationTest](../src/test/java/io/github/xxd763795151/fsconsole/OpsIntegrationTest.java) | 同上环境（独立的模拟 FreeSWITCH，业务时钟可拨动）：能力三态、运行态控制的 428 / 403 / 跨 Profile 网关、原始命令不能绕过、模块保护、注册诊断与清理、模板不能放宽权限、批量任务幂等 / 取消 / 重启不重放、健康检查、通话追踪与诊断、网关诊断、SIP Trace 引用计数 / 仅捕获 / 租约到期 / 重启与重连补发、告警触发 / 确认 / 恢复 / 冷却重开 / 维护窗口、数据保留 |
| V1.5 单元 | `CommandAuthorizerTest`、`CapabilityServiceTest`、`NodeRuntimeCacheTest`、`TemplateRendererTest`、`ChannelTraceSessionTest`、`SipTraceParserTest`、`SipTraceCaptureTest`、`AlarmTrackTest`、`AlarmConditionsTest` | 模块保护、能力判定、网关事件映射、模板校验、追踪匹配与跟随上限、siptrace 逐行 / 整块 / 无缩进 / 无尾分隔行 / 交错 / 紧凑头 / IPv6 / UTF-8 正文长度 / 脱敏解析、按日志通道排除会话日志（Remote SDP）、Profile 推断、告警状态机与条件 |
| 前端 | `npm run build` | TypeScript 检查及生产打包；不等于浏览器交互验收 |

模拟 FreeSWITCH 在 `src/test/java/.../sim/SimulatedFreeSwitch.java`，可用于隔离环境演示和自动化测试。它按命令顺序回复（模拟慢命令时后续回复不会越过之前的回复，与真实 FreeSWITCH 一致），siptrace 开启时交替输出带缩进与尾分隔行的 DEBUG 分片日志，以及无缩进、无尾分隔行的 CONSOLE 整块日志（`Text-Channel: 1`），并在报文中间插入会话通道的多行 `Remote SDP` 日志（`Text-Channel: 3`，分片输出时插在一行的内容与换行之间），验证同一 DEBUG 订阅连接对两种格式的解析且不混入其他日志。另有[根据用户提供的真实日志整理并匿名化的 REGISTER 样本](../src/test/resources/trace/siptrace-console-register.txt)，覆盖请求 / 响应、任意位置分片、Call-ID 和认证信息脱敏；样本回放不等于真实节点联调。核心日志级别模拟对齐 1.10.12 源码：无参数的 `fsctl loglevel` 会设置 `DISABLE(-1)`；HTTP / WS 与 SIP Trace 回归检查自动订阅 / 状态查询不会下发该命令、不会改变节点核心级别，手工执行仍要求状态变更确认。它不能证明真实呼叫质量、FreeSWITCH 最低兼容版本或生产容量。

代码变更按影响范围运行对应检查并记录结果；纯文档变更核对链接、代码依据和格式。上表列出验证入口，不能代替某次变更的实际执行记录。

SIP Trace 前端交互回归：检查默认表格及报文展开、复制、导出；指定 Call-ID 后切换时序图，核对 INVITE / 临时响应 / 200 / ACK / BYE、REGISTER / 认证挑战、错误响应、重传及相同时间消息的顺序和方向。覆盖多个传输 / 地址 / 端口对端、IPv6、不完整 / 截断提示、关键字过滤提示、全屏选择恢复、窄屏布局；快速切换会话和筛选时旧响应不得混入。以 2,000 条消息检查滚动到末尾、点击正文和可见行绘制，实时追加不得抢占选择或强制滚动，选中消息淘汰后清空详情。前端接口模拟可用于验证这些交互，但不能替代真实 FreeSWITCH 联调或生产容量验证。

## 尚待验证的方案

以下是**建议方案**，不是已支持规模或发布承诺：

- 在目标 FreeSWITCH 最老和最新部署版本上建立兼容矩阵，逐项核验节点、Sofia、Channel、bgapi、日志和终端测试，再确定最低兼容版本。
- 分 10 / 30 / 50 节点，以及单节点 100 / 1,000 / 5,000 Channel 进行压测；记录硬件、数据库、采集周期、用户并发和响应大小。普通配置/缓存接口先以 p95 ≤ 1 秒为目标，同时测接入前后的实际呼叫影响。
- 先完成 1 小时稳态和 24 小时持续运行，再注入断线、认证错误、慢查询、数据库不可用、日志过载等故障，观察队列、丢弃量、内存、恢复和审计回退。
- 在目标 MySQL 版本补做迁移、索引、分页、事务、清理和重启回归。采用 MySQL 前后都保持单实例；多实例需另行设计连接归属、Session、幂等和采集去重。
- V1.5 需在真实 FreeSWITCH 上核对的行为：siptrace 在 ESL 日志中的分片方式、`Text-Channel` 取值（当前按 1 识别）与 `sofia tracelevel` 默认级别、`fsctl loglevel` 对 siptrace 输出的影响、网关事件 `Ping-Status` 取值、`startgw` 是否可用（当前未提供界面入口）、B 腿 `Channel-Call-UUID` 是否继承 A 腿、ESL `filter` 对号码值的匹配语义、`load` / `unload` / `reload` 的输出与耗时、`flush_inbound_reg` 对含 `@` 的 Call-ID 的处理。
- 评估开启 SIP Trace（DEBUG 日志连接）与通话追踪对节点 CPU、日志输出和网络的实际影响，再确认 `sipTrace.*`、`channelTrace.*` 上限是否合适。
