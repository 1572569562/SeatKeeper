# SeatKeeper 自习室座位预约系统

软件工程课程集体项目（8 人 / 4 对）。团队仓库：[1572569562/SeatKeeper](https://github.com/1572569562/SeatKeeper)。

系统围绕「预约 → 签到 → 超时释放 / 正常完成 → 信用反馈」这条闭环，由 6 个 Maven 模块组成，包含 5 个应用进程，按 A/B/C/D 四个逻辑角色部署：

- **A 角色**：预约服务（8080）+ MySQL（3306/3307 仅本机）
- **B 角色**：守护节点（无入站端口，每 30 秒调用 A 机内部批处理接口）
- **C 角色**：学生端 + 管理端（JavaFX 桌面程序）
- **D 角色**：通知网关（8082，轮询/推送通知，不直连 MySQL）

> **现场验证拓扑（三机）**：受可用设备限制，现场联调采用三台物理机：**机器 1 = A（服务+MySQL），机器 2 = B（守护节点），机器 3 = C/D 合并（通知网关 + 学生端 + 管理端）**。五个应用进程不变，预约服务、守护节点、通知网关仍分属三台不同机器，满足「多个分布式子系统运行在不同机器」；如有多余机器，可把 D 拆到第 4 台，配置不变。成员 2/5/6 的历史验证记录中写的「四机」是原四角色计划，以本说明的三机现场复核为准。

## 当前状态（2026-12-21）

- main 已合入全部 6 个模块：`common`、`service`、`gateway`、`guardian`、`admin`、`client`。
- 各模块的本机验证均已通过并留有记录（见下方「验证记录」）；**三机现场联调（A / B / C+D）已完成：2026-12-20 六条验收 6/6，2026-12-21 复核 C→A 健康/冒烟与 B→A 8080 连通；真实拔网线仍未做**。W7 已补齐：A 机全栈 `deploy/compose.yml` + `scripts/start-a-machine.ps1`、B/D 机 NSSM 安装脚本（`install-guardian-service.ps1` / `install-gateway-service.ps1`）、Windows 打包 workflow 已合入 main（`package-client-windows.yml`），部署步骤见 [`docs/部署手册.md`](docs/部署手册.md)。
- CI（`.github/workflows/ci.yml`）包含 `unit` → `integration`（真实 MySQL）→ `package` 三个 job；integration profile 已在 failsafe 中排除 `ReservationDialogsIT`（Linux 无 DISPLAY 时不再阻塞），本机有桌面时可用 `mvn -pl seatkeeper-client -Dtest=ReservationDialogsIT test` 单独运行。
- Windows x64 打包 workflow 已合入 main：`.github/workflows/package-client-windows.yml`，支持 `workflow_dispatch` 与 main 相关路径 push，Actions 构建并验证 MSI 后上传产物（约 10–15 分钟）。

## 模块一览

| 模块 | 负责人 | 作用 | 端口 / 形态 |
| --- | --- | --- | --- |
| `seatkeeper-common` | 全员共用 | 统一返回体 `Result`、错误码 | 库 |
| `seatkeeper-service` | 成员 3 / 成员 4 | 业务接口、预约状态机、签到、信用、通知落库、管理员接口、内部批处理接口 | 8080（HTTP） |
| `seatkeeper-gateway` | 成员 6 | 通知网关：轮询通知表 / 调用内部通知接口、会话、WebSocket 推送、游标补拉 | 8082（HTTP/WS） |
| `seatkeeper-guardian` | 成员 5 | 守护节点：每 30 秒调 `expire-batch` / `complete-batch`，退避重试 | 无 HTTP 端口 |
| `seatkeeper-admin` | 成员 7 | JavaFX 管理端：座位管理、预约查询、强制取消、信用调整、统计 | 桌面程序 |
| `seatkeeper-client` | 成员 1 / 成员 2 | JavaFX 学生端：登录、座位图、预约、签到、我的预约、通知 | 桌面程序 |

> 包名说明：`service` / `gateway` / `guardian` 使用 `cn.edu.stu.seatkeeper`，`admin` / `client` 使用 `com.seatkeeper`，目前两个根包并存，不影响运行。

## 环境要求

| 项 | 版本 |
| --- | --- |
| JDK | 17（Temurin；`pom.xml` 中 `release` 为 17） |
| Maven | 3.9+ |
| MySQL | 8.0（团队基线；本地 Docker 示例为 8.0.44） |
| Docker | 24+，Compose v2 |
| OS | Windows / macOS / Linux 均可；JavaFX 平台分类符默认 `win`，macOS 用 `-Djavafx.platform=mac-aarch64` 或 `mac` |

## 快速开始

### 1. 准备 `.env`

```powershell
Copy-Item .env.example .env
```

编辑 `.env`，替换数据库密码占位值；`MYSQL_PASSWORD` 与 `DB_PASSWORD` 保持一致。`.env` 已被 Git 忽略，**不要提交**。

### 2. 起 MySQL（本机开发）

```powershell
docker compose --env-file .env -f deploy/compose.mysql.yml up -d mysql
docker compose --env-file .env -f deploy/compose.mysql.yml ps
```

本地开发默认端口 `3307`（避免与本机已有 MySQL 冲突）；按手册部署到 A 机时改为 `3306`。

### 3. 构建

```powershell
mvn -q -DskipTests package
```

期望构建 6 个模块成功。

### 4. 按顺序启动

```powershell
# A 机：预约服务（自动读 .env，校验 JDK 17，加载演示数据）
pwsh -File .\scripts\start-service.ps1 -JavaHome $env:JAVA_HOME -Demo

# D 机：通知网关（8082）
mvn -q -DskipTests -pl seatkeeper-gateway -am package
seatkeeper-gateway\start-gateway.bat

# B 机：守护节点（每 30 秒一轮；--once 只跑一轮）
mvn -q -DskipTests -pl seatkeeper-guardian -am package
seatkeeper-guardian\start-guardian.bat

# C 机：学生端（默认 mock 模式；在 client.properties 改 api.mode=rest 连真实服务）
mvn -pl seatkeeper-client javafx:run

# C 机：管理端
mvn -pl seatkeeper-admin javafx:run
# 或指定后端地址：
mvn -pl seatkeeper-admin javafx:run -Dapp.server.baseUrl=http://<A机>:8080 -Dapp.auth.mode=http
```

### 5. 验证

```powershell
curl http://127.0.0.1:8080/api/v1/health
curl http://127.0.0.1:8082/actuator/health
powershell -ExecutionPolicy Bypass -File scripts\smoke-quick.ps1 -BaseUrl http://127.0.0.1:8080
```

`/api/v1/health` 返回 `code=OK`、`database=UP`；网关 `/actuator/health` 返回 `UP`。

## 演示账号（仅 `demo` profile）

由 `DemoAccountInitializer` 在 `demo` profile 下创建，并在同一事务内建立 `credit` 行：

| 学号 | 角色 | 密码 |
| --- | --- | --- |
| `20230101`、`20230102` | STUDENT | `Demo@123456`（可用 `DEMO_PASSWORD` 覆盖） |
| `90000001` | ADMIN | 同上 |

> 默认 profile 只执行 V1 表结构，不创建演示账号；演示/验收请用 `--spring.profiles.active=demo` 或 `start-service.ps1 -Demo`。

## 配置项

| 配置 | 环境变量 | 说明 |
| --- | --- | --- |
| 服务绑定地址 | `SERVER_ADDRESS` | 默认 `127.0.0.1`；三机现场部署时改为 A 机内网地址 |
| 服务端口 | `SERVER_PORT` | 默认 `8080` |
| 数据库 | `DB_URL` / `DB_USER` / `DB_PASSWORD` | 默认 `jdbc:mysql://127.0.0.1:3307/seatkeeper`，部署 A 机改 3306 |
| JWT 密钥 | `JWT_SECRET` | 至少 32 字节，默认值仅供本机开发 |
| 内部密钥 | `INTERNAL_TOKEN` | 守护节点与网关共享，默认值仅供本机开发 |
| 演示密码 | `DEMO_PASSWORD` | 仅 `demo` profile 建号用 |
| 网关上游地址 | `GATEWAY_SERVICE_BASE_URL` | 指向 A 机预约服务 |
| 守护上游地址 | `GUARDIAN_SERVICE_BASE_URL` | 指向 A 机预约服务 |
| 学生端配置 | `client.properties` | `api.mode=mock/rest`、`api.baseUrl`、`gateway.baseUrl`、`gateway.enabled` |
| 管理端配置 | 系统属性 / 环境变量 | `-Dapp.server.baseUrl=`、`-Dapp.auth.mode=http` |

## 接口分组

| 分组 | 前缀 | 鉴权 | 调用方 |
| --- | --- | --- | --- |
| 认证 | `/api/v1/auth/**` | 无 | 学生端、管理端 |
| 目录 | `/api/v1/seats`、`/api/v1/slots` | 用户 JWT | 学生端 |
| 预约 | `/api/v1/reservations/**` | 用户 JWT | 学生端 |
| 通知 | `/api/v1/notifications/**` | 用户 JWT | 学生端 |
| 管理 | `/api/v1/admin/**` | JWT + `ADMIN` | 管理端 |
| 内部 | `/api/v1/internal/**` | `X-Internal-Token` | 守护节点、网关 |
| 网关 | `http://<D>:8082/api/v1/gateway/**`、`/ws/notifications` | 会话 / 握手参数 | 学生端 |

完整字段、状态码与示例见 [`contracts/openapi.yaml`](contracts/openapi.yaml)；网关协议见 [`docs/网关WebSocket协议.md`](docs/网关WebSocket协议.md)、[`docs/网关客户端接入.md`](docs/网关客户端接入.md)。

## 数据与一致性约定

- 7 张业务表：`app_user`、`seat`、`slot`、`reservation`、`credit`、`credit_log`、`notification`；迁移脚本 `V1__schema.sql`、`V3__checked_in_at.sql`（`V2__demo_data.sql` 在 `db/demo`，仅 demo profile 加载）。
- 活动预约使用生成列 + 两组唯一索引（`active_seat_id, slot_start`、`active_user_id, slot_start`），不依赖“先查空闲再插入”；取消/过期后生成列为 NULL，座位可重新预约。
- `slot_start` 必须命中 `slot` 表的固定时段；预约插入通过 `INSERT ... SELECT` 从 `slot` 取结束时间，并用组合外键阻止伪造结束时间。
- 状态迁移带 `status + version` 条件；信用使用 `READ_COMMITTED`、信用主键行锁、`credit_log(reservation_id, reason)` 唯一键保证幂等，勿擅自覆盖隔离级别。
- 通知发送锁同一用户的 credit 行直到事务提交，避免通知 ID 先分配后提交乱序导致游标漏消息；网关按 `afterId` 游标补拉，WebSocket 与 HTTP 轮询共用会话。
- 签到窗口为 `[slotStart, slotStart+15min]`（早到不能签到）；签到必须有正确的座位码。
- 守护节点不直连数据库，只调内部接口；只扣一次由服务端状态条件更新与唯一键保证。

## 测试与运维

普通单测（不连数据库）：

```powershell
mvn clean verify
```

真实 MySQL 集成测试（目标库名必须以 `_test` 结尾，测试会清表，不要用手工演示库）：

```powershell
$env:SEATKEEPER_TEST_DB_URL='jdbc:mysql://127.0.0.1:3307/seatkeeper_test?serverTimezone=Asia/Shanghai'
$env:SEATKEEPER_TEST_DB_USER='你的测试库账号'
$env:SEATKEEPER_TEST_DB_PASSWORD='你的测试库密码'
mvn -Pintegration verify
```

常用脚本：

| 脚本 | 用途 |
| --- | --- |
| `scripts/smoke-quick.ps1` | 健康检查、未登录拦截；提供账号/内部 Token 后可追加登录查询与内部接口检查（PS 5.1 可跑） |
| `scripts/smoke-member3.ps1` | 服务端全链路 14 项（需 PowerShell 7.2+） |
| `scripts/smoke-member5.ps1` | 守护节点闭环 12 项 |
| `scripts/smoke-member6-w4.ps1` | 网关轮询/投递冒烟 |
| `scripts/simulate-ws-clients.ps1` | WebSocket 隔离/重连/心跳 |
| `scripts/drill-member5.ps1 -Case All` | 守护节点故障演练 D1–D4（14 项） |
| `scripts/simulate-member2-client.ps1` | 学生端联调模拟 |
| `scripts/start-a-machine.ps1` | A 机一条命令：构建并启动 MySQL+预约服务，轮询 `/api/v1/health` |
| `scripts/install-gateway-service.ps1` | C/D 机通知网关 NSSM 服务：install/start/stop/restart/remove/status |
| `scripts/backup.ps1` / `restore.ps1` / `reset-demo.ps1` / `explain.ps1` | 备份、恢复、重置演示数据、EXPLAIN |

部署（当前验证拓扑：三机；逻辑四角色 A/B/C/D）：

- **机器 1（A）**：`SERVICE_BIND=0.0.0.0`，放行 8080；一条命令 `pwsh -File scripts/start-a-machine.ps1`（内部执行 `docker compose --env-file .env -f deploy/compose.yml up -d --build`，MySQL 8.0 + 预约服务容器，MySQL 只映射到本机回环；`MYSQL_PORT` 按手册改 3306 或保留 3307）。
- **机器 2（B）**：守护节点用 `scripts/install-guardian-service.ps1 -Action install`（NSSM，需管理员）或 `deploy/guardian.service`（systemd）常驻；`GUARDIAN_SERVICE_BASE_URL` 指向 A 机，`INTERNAL_TOKEN` 与 A/C 机网关一致。
- **机器 3（C+D 合并）**：
  - 通知网关独立进程 8082：`GATEWAY_SERVICE_BASE_URL` 指向 A 机，`INTERNAL_TOKEN` 与 A/B 一致；放行 8082；NSSM 常驻用 `scripts/install-gateway-service.ps1 -Action install`。
  - 学生端 `client.properties` 改为 `api.mode=rest`、`api.baseUrl=http://<A>:8080`、`gateway.baseUrl=http://<机器3>:8082`。
  - 管理端通过 `-Dapp.server.baseUrl=http://<A>:8080 -Dapp.auth.mode=http` 启动。
- **可选四机**：如有第 4 台机器（D），只需把通知网关迁到 D 机，并把学生端 `gateway.baseUrl` 改成 `http://<D>:8082`、D 机放行 8082；A 的 `INTERNAL_TOKEN` 需与 D 一致。预约服务和守护节点配置不变。

三机部署、`.env` 配置矩阵、一条命令启动、NSSM 注册、停服务/停网关演练与回滚见 [`docs/部署手册.md`](docs/部署手册.md)；数据库备份/恢复/重置/EXPLAIN 的详细说明见 [`docs/运维说明.md`](docs/运维说明.md)；查询计划记录见 [`docs/EXPLAIN检查.md`](docs/EXPLAIN检查.md)。

## 验证记录与文档

| 文档 | 内容 |
| --- | --- |
| [`docs/成员2验证记录.md`](docs/成员2验证记录.md) | 学生端交付、204 项测试、本机预演（停网关/断网/续传） |
| [`docs/成员3验证记录.md`](docs/成员3验证记录.md) | 服务端接口、鉴权、预约/签到/取消、管理端与内部接口 |
| [`docs/成员5验证记录.md`](docs/成员5验证记录.md) | 守护节点 62 项单测、冒烟 12/12、演练 14/14、NSSM 与重启自启 |
| [`docs/成员6验证记录.md`](docs/成员6验证记录.md) | 网关轮询、游标补拉、WebSocket 与演练结果 |
| [`docs/验证记录.md`](docs/验证记录.md) | 成员 4 数据层验证（33 项回归、备份恢复、Docker/原生 MySQL） |
| [`docs/回归清单.md`](docs/回归清单.md) | 演示前 6 条验收 + 三机现场复核清单（已更新） |
| [`docs/测试用例.md`](docs/测试用例.md) | 33 条用例与当前状态（已更新） |
| [`docs/测试计划.md`](docs/测试计划.md) | 测试分层、环境、入口/出口准则、当前风险 |
| [`docs/数据字典.md`](docs/数据字典.md)、[`docs/DDL说明.md`](docs/DDL说明.md)、[`docs/建表语句_中文注释.sql`](docs/建表语句_中文注释.sql) | 7 张业务表说明 |
| [`docs/数据层交接.md`](docs/数据层交接.md)、[`docs/架构说明-成员3.md`](docs/架构说明-成员3.md) | 分层与交接说明 |
| [`docs/学生端说明.md`](docs/学生端说明.md)、[`docs/学生端安装与卸载.md`](docs/学生端安装与卸载.md)、[`docs/学生端自测清单.md`](docs/学生端自测清单.md) | 学生端使用与安装（三机验证时网关地址填机器 3） |
| [`docs/网关WebSocket协议.md`](docs/网关WebSocket协议.md)、[`docs/网关客户端接入.md`](docs/网关客户端接入.md) | 网关协议与接入 |
| [`docs/部署手册.md`](docs/部署手册.md) | 三机部署、Docker Compose、NSSM 服务、CI、演练与回滚 |
| [`docs/运维说明.md`](docs/运维说明.md) | 备份、恢复、重置、EXPLAIN |
| [`seatkeeper-gateway/README.md`](seatkeeper-gateway/README.md)、[`seatkeeper-guardian/README.md`](seatkeeper-guardian/README.md)、[`seatkeeper-client/README.md`](seatkeeper-client/README.md)、[`seatkeeper-admin/README.md`](seatkeeper-admin/README.md) | 各模块说明（service 无单独 README，接口与规则见契约和成员 3 文档） |

## 已知限制与待办

1. **三机现场联调已完成**：2026-12-20 六条验收 6/6（含手动停服务/停网关），2026-12-21 C→A smoke 13/0/0、7/0/6，B→A 8080 TCP 成功；四机真机未做（当前交付按三机拓扑），真实拔网线仍未做。
2. **Windows 打包 workflow 已合入 main**：`package-client-windows.yml` 支持 `workflow_dispatch` 与 main 相关路径 push，不再固定分支/旧提交 `ref`；成员6记录 Windows x64 Actions 已验证 MSI 构建、安装、双模式登录、卸载与产物上传。
3. **CI 的 JavaFX UI 测试**：`ReservationDialogsIT` 在 integration profile 的 failsafe 中已排除（Linux 无 DISPLAY 时不再阻塞）；本机有桌面时可用 `mvn -pl seatkeeper-client -Dtest=ReservationDialogsIT test` 单独运行。
4. **slot 只演示了固定日期**：演示数据有 7 个 2 小时时段，换日期需要生成/插入对应 `slot` 行（目前没有自动生成未来日期的脚本）。
5. **包名不统一**：`service/gateway/guardian` 为 `cn.edu.stu.seatkeeper`，`admin/client` 为 `com.seatkeeper`；不影响运行，后续统一时可批量调整。
6. **管理端信用调整必须绑定一条该学生的预约**（`credit_log.reservation_id NOT NULL`），且同一预约同一原因只能调整一次。
7. **预约服务端口 8081 未使用**（按手册预留）。
8. **本机性能基线**：座位图 p95 6.4 ms、20 并发 p95 44.3 ms（成员 3 记录，要求 <300 ms）；200 并发 JMeter 压测待补（三机现场功能联调已通过）。
9. `slot` 结束时间只能来自固定时段；早到不能签到，签到窗口为 `[slotStart, slotStart+15min]`。
10. 数据库结构已有 `V3__checked_in_at.sql`，`reservation` 暂无 `created_at` / `cancel_reason`；如需按创建时间排序或记录取消原因，后续新增 V4 迁移，不要修改已执行的 V1。

## 分工与交付

- 成员 1 / 2：学生端（JavaFX，Mock/REST/WebSocket 双模式）、打包与演示
- 成员 3：服务端领域（6 个 Controller、JWT、业务规则、内部接口）
- 成员 4：数据与平台（DDL、Mapper、持久化组件、验证与运维脚本）
- 成员 5：守护节点（30 秒调度、内部批处理、退避重试、NSSM/ systemd）
- 成员 6：通知网关（轮询、会话、游标补拉、WebSocket）
- 成员 7：管理端（JavaFX，HTTP/Mock 双实现）
- 成员 8：质量与发布（测试计划、用例、回归/发布清单、CI、冒烟脚本）

统一返回体 `Result`：`{code, message, data}`，成功码 `OK`；错误码与 HTTP 状态码见 [`contracts/openapi.yaml`](contracts/openapi.yaml)。
