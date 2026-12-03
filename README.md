# FreeSWITCH Console

基于 ESL 的 FreeSWITCH 多节点可视化运维管理平台。

A lightweight web-based console for managing, operating, and monitoring multiple FreeSWITCH nodes via ESL.

架构、关键设计和数据库说明见 [doc/README.md](doc/README.md)；后续开发需遵守的产品范围、低负载与安全约束见 [AGENTS.md](AGENTS.md)。

## 功能

| 模块 | 内容 |
| --- | --- |
| 工作台 | 节点总数/在线/离线、Channel/Call 汇总、SPS、网关正常/异常、节点状态列表、最近 1 小时并发趋势、最近操作；按全部/分组/节点筛选；只读缓存 |
| 节点管理 | 节点增删改、分组、标签、分步连接测试（TCP→认证→API→版本→状态）、节点详情、ESL 连接状态与变化记录、手动重连/断开 |
| ESL 连接 | 每节点命令连接 + 事件连接（HEARTBEAT、sofia::gateway_state），日志连接按需建立；指数退避自动重连；认证失败不无限重试；应用重启后自动恢复 |
| 能力探测 | 节点详情中的能力矩阵（支持 / 不支持 / 未知），依据连接后 `show modules` 中的模块与 API 名称；探测失败或结果截断为“未知”，不为探测改变节点状态 |
| 实时通话 | 全部/分组/节点 Channel 列表，按 UUID/主叫/被叫/状态/关键字/SIP Call-ID 搜索，UUID 跨节点定位，Channel 详情（SIP/RTP/Codec/关联 Leg/全部变量，支持过滤与复制） |
| 通话控制 | 挂断、转接、保持/恢复、录音开始/停止、白名单内变量修改；全部二次确认 + 审计 |
| SIP 管理 | Sofia Profile 列表与详情、网关列表与详情（按 节点+Profile+名称 定位，NOREG 不判为故障）、SIP 注册按需查询与诊断 |
| 运行态控制 | Profile 启动 / 重新扫描 / 停止 / 重启，网关注册 / 注销 / 运行态删除（操作前核对网关所属 Profile），按 Call-ID 清理单个注册，模块加载 / 卸载 / 重载；按实际下发的命令与原始命令共用风险分级和权限映射，二次确认 + 审计；`mod_event_socket`、`mod_commands` 及设置中的受保护模块禁止卸载 / 重载；不修改 XML 持久化配置 |
| 终端测试 | 从 SIP 注册列表呼叫指定 Contact 并播放音频（指定次数）、同节点双终端顺序呼叫并桥接；只拨所选 Contact，不呼叫分机的其他终端；区分命令已提交 / 呼叫已建立 / 测试已结束；手动结束、最大时长由 FreeSWITCH 侧 sched_hangup 保证；断连后标记状态待确认并按 UUID 核验；权限 `sip:test:*` + 二次确认 + 审计 |
| 模块管理 | 已加载模块与接口列表，支持模块加载 / 卸载 / 重载；`mod_event_socket`、`mod_commands` 及设置中的受保护模块禁止卸载 / 重载 |
| 命令控制台 | api / bgapi（Job-UUID 跟踪、区分提交与最终结果、超时）、常用命令库（参数类型校验）、风险分级与二次确认、命令历史（脱敏） |
| 命令模板 | 管理带参数的命令模板（参数类型校验，首个词必须是字面量命令名）；执行时按渲染结果走原始命令的授权，模板不能放宽权限 |
| 任务中心 | 批量查询状态 / 版本 / 模块 / Sofia、批量刷新、批量 reloadxml、批量执行授权命令；requestId 幂等，单任务并发与节点数、超时、结果大小受限；高风险命令逐节点串行、失败即停；取消只影响未下发节点；平台重启后标记“结果未知 / 未下发”，不重放 |
| 健康检查与诊断 | 单节点健康检查（受命令数、时长、结果大小预算约束，记录为任务）；通话诊断（Channel 详情、关联 Channel，以及追踪会话采集到的事件、挂断原因与 RTP 统计）；网关诊断（状态、所属 Profile、最近状态事件与失败信息，NOREG 不判为故障） |
| 通话追踪 | 按进行中的 Channel UUID 或主被叫号码追踪 Channel 生命周期事件，跟随同一呼叫的其他腿与桥接对端；按需连接、ESL 过滤、限时限量、只在内存中保存；不订阅 DTMF |
| SIP Trace | 托管模式（同一 Profile 的会话共享一次开启，租约到期或最后一个会话结束时关闭，只关闭平台自己开启的跟踪）或仅捕获模式（siptrace 已在平台外开启）；解析请求 / 响应、按 Call-ID 汇总、关键字过滤、导出；消息表格 / 单 Call-ID 信令时序图切换，点击箭头查看报文，支持全屏；认证信息与 SRTP 密钥脱敏；平台重启或重连后对遗留跟踪补发关闭 |
| 实时日志 | WebSocket 推送；多人查看同一节点共享订阅；级别/关键字过滤、自动滚动、暂停、清空、导出；限速、环形缓冲、自动停止、脱敏 |
| 基础监控 | 各节点当前指标；1h / 24h / 7d 趋势（Channel、Call、SPS、在线节点、网关异常、ESL 耗时、重连次数） |
| 告警 | 节点离线、ESL 认证失败、状态查询 / 后台采集失败、网关 / Profile 异常，以及默认停用的 Channel 数、SPS、ESL 命令失败率阈值样例；持续时间、恢复值与恢复持续（防抖）、冷却期内重新打开、维护窗口、确认；只读取平台内存运行态，只在平台内展示（顶部告警角标、工作台、节点详情） |
| 用户权限 | RBAC（超级管理员 / 运维管理员 / 只读用户 + 自定义角色），节点范围按分组授权，后端强制校验 |
| 操作审计 | 用户、时间、来源 IP、类型、节点、对象、参数摘要、结果、耗时；敏感信息脱敏；写库失败写入回退日志 |
| 系统设置 | 超时、重连、采集周期、并发限制、缓存时间、日志上限、事件队列上限、保留期限等在线配置；每日低峰小批量清理 |

## 运行环境

- JAR / 源码构建：JDK 21+、Maven 3.8+、Node.js 20+（Maven 构建时自动调用 npm）
- 容器部署：Docker 24+ 与 Docker Compose v2+

## Docker 部署

镜像仓库：`xiaodonggg/freeswitch-console`（[Docker Hub](https://hub.docker.com/r/xiaodonggg/freeswitch-console)）。

### 1. 使用 Docker Compose 拉取并启动（推荐）

仓库根目录已提供 [docker-compose.yml](docker-compose.yml)，默认拉取 `xiaodonggg/freeswitch-console:latest` 并挂载 `./data` 与 `./logs`：

```bash
docker compose pull
docker compose up -d
docker compose logs -f
```

常用维护命令：

```bash
# 指定镜像版本或宿主机端口启动（默认 tag=latest、port=9031）
FSCONSOLE_IMAGE_TAG=1.0.0 FSCONSOLE_PORT=9031 docker compose up -d

# 更新到最新镜像并重建容器（保留 ./data 与 ./logs）
docker compose pull && docker compose up -d

# 停止并移除容器
docker compose down
```

### 2. 使用 docker 命令直接拉取运行

```bash
docker pull xiaodonggg/freeswitch-console:latest

docker run -d \
  --name freeswitch-console \
  --restart unless-stopped \
  -p 9031:9031 \
  -v ./data:/app/data \
  -v ./logs:/app/logs \
  --add-host=host.docker.internal:host-gateway \
  xiaodonggg/freeswitch-console:latest
```

### 3. 首次登录与数据持久化说明

- 启动后访问 `http://<host>:9031`，默认管理员账号 `admin`、初始密码 `123456`（首次登录强制修改密码）。
- 可通过环境变量 `FSCONSOLE_SECURITY_INIT_ADMIN_PASSWORD` 修改初始密码；将其置空时，首次启动会随机生成密码并打印在容器日志中（`docker compose logs freeswitch-console` 搜索「已创建初始管理员账号」）。
- 默认使用 H2 文件数据库，数据与自动生成的加密密钥保存在 `./data`（`fsconsole.mv.db`、`secret.key`），也可通过 `FSCONSOLE_SECURITY_SECRET_KEY` 传入 Base64 编码的 32 字节密钥。**请妥善备份密钥；不要让两个独立容器实例共享同一个 H2 数据目录。**
- `./logs` 保存应用日志 `fsconsole.log` 与审计回退日志 `audit-fallback.log`。
- 容器内已配置 `host.docker.internal` 映射，添加同宿主机上的 FreeSWITCH 节点时主机地址可填写 `host.docker.internal` 或宿主机局域网 IP。

### 4. 容器切换外部 MySQL

提前在 MySQL 中创建空库 `fsconsole`，在 [docker-compose.yml](docker-compose.yml) 中取消对应环境变量注释（或通过 `docker run -e` 传入）：

```yaml
SPRING_PROFILES_ACTIVE: mysql
FSCONSOLE_DB_URL: "jdbc:mysql://mysql-host:3306/fsconsole?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true"
FSCONSOLE_DB_USER: fsconsole
FSCONSOLE_DB_PASSWORD: "******"
```

容器内不要将外部 MySQL 地址写为 `127.0.0.1`（容器内回环地址指向容器自身，应使用数据库主机名/IP 或 `host.docker.internal`）。切换 MySQL 后仍为单实例运行模型。

### 5. 本地从源码构建镜像

```bash
docker build -t xiaodonggg/freeswitch-console:1.0.0 .
```

## 构建与启动

### 1. 构建发布包

```bash
mvn clean package
```

构建完成后会在 `target/` 下生成可执行 JAR（`target/freeswitch-console-1.0.0.jar`）与可部署压缩包（`target/freeswitch-console-1.0.0.zip`）。

只构建后端（跳过前端）：`mvn package -Dskip.frontend=true`。

### 2. 解压部署与脚本启停

将 `target/freeswitch-console-1.0.0.zip` 解压到部署目录后，目录结构如下：

```text
freeswitch-console-1.0.0/
├── bin/
│   ├── start.bat              # Windows 前台启动脚本
│   ├── start.sh               # Linux 后台启动脚本
│   └── stop.sh                # Linux 优雅停止脚本
├── config/
│   ├── application.yml        # 外部主配置（优先级高于 JAR 内置默认配置）
│   └── application-mysql.yml  # MySQL Profile 配置
├── lib/
│   └── freeswitch-console-1.0.0.jar
└── README.md
```

Windows 启动（前台运行，支持透传 Spring Boot 参数）：

```bat
cd freeswitch-console-1.0.0
bin\start.bat
```

Linux 启停（后台运行，日志输出到 `logs/fsconsole.log`，启动控制台输出到 `logs/console.out`）：

```bash
cd freeswitch-console-1.0.0
./bin/start.sh
./bin/stop.sh
# 超时未退出且确认需要强杀时使用：
./bin/stop.sh --force
```

脚本会校验 Java 21+ 并以解压根目录为工作目录启动，默认加载 `./config/` 下的配置文件并在同目录下创建 `./data` 与 `./logs`。可通过环境变量 `JAVA_HOME`、`JAVA_OPTS` 调整 JDK 与 JVM 参数，也可向 `start.bat` / `start.sh` 追加参数（如 `--spring.profiles.active=mysql`、`--server.port=9031`）；`stop.sh` 支持通过 `STOP_TIMEOUT` 调整等待优雅退出的秒数（默认 30 秒）。

也可直接运行 JAR：

```bash
java -jar target/freeswitch-console-1.0.0.jar
```

打开 `http://<host>:9031`，使用 `admin` 登录。首次启动时：

- 默认使用 `fsconsole.security.init-admin-password`（默认 `123456`）；
- 若将该配置留空，则随机生成初始密码并在启动日志中打印一次（搜索「已创建初始管理员账号」）。

首次登录必须修改密码。

## 数据库

默认 H2 文件数据库：`./data/fsconsole.mv.db`，无需额外安装。**不要让两个独立服务实例共享同一个 H2 文件。**

切换 MySQL（需提前创建空库 `fsconsole`，表结构由 Flyway 自动创建）：

```bash
java -jar freeswitch-console-1.0.0.jar --spring.profiles.active=mysql \
  --spring.datasource.url="jdbc:mysql://127.0.0.1:3306/fsconsole?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai" \
  --spring.datasource.username=fsconsole --spring.datasource.password=******
```

也可使用环境变量 `FSCONSOLE_DB_URL` / `FSCONSOLE_DB_USER` / `FSCONSOLE_DB_PASSWORD`。迁移脚本位于 `src/main/resources/db/migration/{h2,mysql}`。

## 主要配置

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `server.port` | 9031 | Web 端口 |
| `fsconsole.data-dir` | ./data | H2 数据与密钥文件目录 |
| `fsconsole.log-dir` | ./logs | 应用日志、审计回退日志 |
| `fsconsole.security.secret-key` | 空 | ESL 密码加密密钥（Base64 的 32 字节）。为空时自动生成 `${data-dir}/secret.key`，**请备份**，丢失后已保存的 ESL 密码无法解密 |
| `fsconsole.security.init-admin-password` | 123456 | 初始管理员密码，置空时随机生成并在首次启动日志中打印一次 |
| `fsconsole.esl.job-timeout` | 5m | bgapi 结果最长等待时间 |
| `fsconsole.esl.startup-stagger` | 300ms | 启动时各节点建立连接的间隔 |

其余运维参数（超时、并发、采集周期、缓存、日志、保留期限、可修改的 Channel 变量白名单、录音目录等）在「系统管理 → 系统设置」中在线调整。

## FreeSWITCH 侧准备

`autoload_configs/event_socket.conf.xml`：

```xml
<param name="listen-ip" value="0.0.0.0"/>
<param name="listen-port" value="8021"/>
<param name="password" value="请修改默认密码"/>
<param name="apply-inbound-acl" value="console_acl"/>
```

并在 `acl.conf.xml` 中只允许平台所在主机访问 ESL 端口。

终端测试的音频地址是 FreeSWITCH 主机上的文件路径（FreeSWITCH 进程需有读取权限）；使用 HTTP/HTTPS 音频需节点加载 `mod_http_cache`。测试进行中平台为该节点额外建立一条 Channel 事件连接，只按 Unique-ID 接收测试通话的事件，测试结束 60 秒后自动关闭。

通话追踪与 SIP Trace 也各自按需建立一条连接，无会话时释放；因此单个节点最多同时有 6 条 ESL 连接（命令、基础事件常驻，实时日志、终端测试事件、通话追踪事件、SIP Trace 日志按需）。SIP Trace 经 DEBUG 级别日志捕获：核心日志级别未允许 DEBUG 时可能捕获不到报文。平台不自动查询或修改核心日志级别，显示未知并提示管理员核对；无参数的 `fsctl loglevel` 在 FreeSWITCH 1.10.12 等版本会禁用日志，不能用于只读查询。开启 siptrace 会增加节点日志输出，请按需短时使用。

## 低负载设计要点

- 所有命令经统一调度中心（`EslCommandGateway`）：节点级有界队列、单节点并发与重查询并发限制、全局并发限制、交互优先于后台采集、超时、结果大小截断。
- 相同请求合并在途执行并短期缓存；状态变更后使相关缓存失效。工作台与节点列表只读运行态缓存。
- 后台只做低频轻量采集（status / 计数 / sofia xmlstatus），每个节点每个任务使用稳定错峰偏移 + 抖动，不重叠，失败指数退避；完整 Channel 列表、注册信息、模块列表等按需查询。
- 事件连接只订阅必要事件，积压超过上限时丢弃并标记数据可能不完整、触发补采；日志限速并在无人查看时释放连接。
- 监控指标按分钟聚合、有界队列批量写库，数据库异常时退避暂停，不影响审计写入。
- 通话追踪、SIP Trace 按需连接、无会话即释放，会话数、事件 / 报文数量和捕获速率有上限；健康检查与诊断受单次命令数、时长、结果大小和单节点并发 1 约束；批量任务限制并发节点与任务数；告警评估只读内存运行态，不为告警下发 ESL 命令。
- 平台故障不影响 FreeSWITCH 呼叫业务：平台只是 ESL 客户端。

## 安全要点

- 命令风险分级：只读 / 一般状态变更 / 高风险 / 禁止。`system`、`bg_system`、`spawn`、脚本执行（lua/perl/python/js）、`eval`/`expand`、`sched_api`、含 `${...}` 展开表达式或换行的命令一律禁止；未登记命令按高风险处理。
- 原始命令与可视化功能共用同一套权限映射（如 `uuid_kill` 需要 `call:hangup`、`sofia profile … restart` 需要 `profile:control` + `command:dangerous`），可视化运行态操作按实际下发的命令授权，任一入口都无法绕过另一入口；批量执行状态变更命令另需 `task:change`；状态变更与高风险操作需要服务端校验的二次确认（HTTP 428）。
- ESL 密码 AES-GCM 加密存储，不返回前端、不写日志；日志、命令结果、审计、Channel 变量中的认证字段脱敏，日志中号码可选脱敏。
- Session + Cookie 认证、CSRF 防护、登录失败锁定、首次登录强制改密；禁用用户/重置密码/角色变更后其会话立即失效。

## 开发

```bash
# 后端
mvn spring-boot:run -Dskip.frontend=true
# 前端（代理 /api、/ws 到 9031）
cd frontend && npm install && npm run dev
```

测试（含基于模拟 FreeSWITCH 的端到端测试；运行 Maven 的 JDK 必须是 21，可用 `mvn -v` 确认）：

```bash
mvn test -Dskip.frontend=true
```

本地演示可启动模拟 FreeSWITCH（ESL 密码 ClueCon，启动后打印端口）：

```bash
mvn -q test-compile dependency:build-classpath -Dmdep.outputFile=target/test-cp.txt -Dmdep.includeScope=test -Dskip.frontend=true
java -cp "target/test-classes:$(cat target/test-cp.txt)" io.github.xxd763795151.fsconsole.sim.SimulatedFreeSwitch
```

（Windows 下 classpath 分隔符为 `;`。）

## 目录结构

```
src/main/java/io/github/xxd763795151/fsconsole/
  esl/         ESL 连接管理、统一调度中心、命令风险策略、输出解析
  collector/   后台采集调度、运行态缓存、监控指标写入
  node/        节点、分组、标签、节点范围授权
  call/ sip/ module/ console/ log/ monitor/ dashboard/   业务模块
  siptest/     SIP 终端放音与双终端桥接测试、事件跟踪及恢复
  task/        批量运维任务与任务中心（执行器、恢复）
  diagnose/    健康检查、通话诊断、网关诊断
  trace/       通话追踪（Channel 事件）与 SIP Trace
  alarm/       告警规则、评估引擎、告警记录与维护窗口
  system/      用户、角色、设置、审计
  security/ config/ common/ retention/
src/assembly/  打包配置与 Windows / Linux 启停脚本
frontend/      Vue 3 + TypeScript + Element Plus
doc/           架构、设计、数据库、开发与验证说明
AGENTS.md      面向智能体的产品上下文与开发约束
Dockerfile     多阶段 Docker 镜像构建文件
.dockerignore  Docker 构建上下文忽略规则
docker-compose.yml  Docker Compose 部署配置
```
