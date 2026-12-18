# seatkeeper-guardian · 守护节点

独立进程，部署在机器 B，**无入站端口**：每 30 秒调用预约服务的内部批处理接口，把「超时未签到」推进为 `EXPIRED`、「已结束仍使用中」推进为 `COMPLETED`。

不直连数据库、不判定业务规则、不在本地保存任何进度——「只扣一次」由服务端的「状态 + version 条件更新」和 `credit_log(reservation_id, reason)` 唯一键保证，所以本进程可以在任何时刻被杀掉、重启、重复调用。

## 构建与启动

```cmd
:: 在仓库根目录
mvn -B -ntp -DskipTests -pl seatkeeper-guardian -am package

:: 只跑一轮（脚本与联调用）
java -jar seatkeeper-guardian\target\seatkeeper-guardian.jar --once

:: 常驻
java -jar seatkeeper-guardian\target\seatkeeper-guardian.jar
```

启动脚本（会读 `.env` 并校验 JDK17）：

```powershell
pwsh -File .\scripts\start-guardian.ps1 -JavaHome $env:JAVA_HOME
pwsh -File .\scripts\start-guardian.ps1 -Once -JavaHome $env:JAVA_HOME
```

## 配置

优先级：命令行 `--key=value` > 环境变量 > 默认值。脚本会从 `.env` 注入环境变量，Java 侧不直接读文件。

| 参数 | 环境变量 | 默认 | 说明 |
|---|---|---|---|
| `serviceBaseUrl` | `GUARDIAN_SERVICE_BASE_URL`（兼容 `SERVICE_BASE_URL`） | `http://127.0.0.1:8080` | B 机部署时改成 A 机内网地址 |
| `internalToken` | `INTERNAL_TOKEN` | `dev-internal-token-change-me` | 必须与 service 一致，≥16 字符 |
| `intervalSeconds` | `GUARDIAN_INTERVAL_SECONDS` | `30` | 手册规定 30 秒一轮 |
| `batchLimit` | `GUARDIAN_BATCH_LIMIT` | `100` | 服务端允许 1—200 |
| `maxRounds` | `GUARDIAN_MAX_ROUNDS` | `5` | 单轮最多几批；启动首轮用 20 批补跑 |
| `catchupRounds` | `GUARDIAN_CATCHUP_ROUNDS` | `20` | 首轮补跑上限，不能小于 `maxRounds` |
| 连接/读超时 | `GUARDIAN_CONNECT_TIMEOUT_MS` / `GUARDIAN_READ_TIMEOUT_MS` | `5000` / `30000` | 超时按可重试处理 |
| 日志文件 | `GUARDIAN_LOG_FILE` | 空（只打控制台） | 追加写入 UTF-8 |

## 日志与指标

事件日志固定一行，便于 `findstr`/`rg` 与录屏：

```text
2026-12-11T04:07:18+08:00 level=INFO event=round round=1 expire_processed=3 expire_skipped=0 expire_failed=0 complete_processed=1 complete_skipped=0 complete_failed=0 rounds=2 duration_ms=92 failure_streak=0 expiry_lag_seconds=30
```

| 指标 | 定义 | 用途 |
|---|---|---|
| `expiry_lag_seconds` | 本轮开始 − 上一轮成功时刻（首轮 0） | 证明巡检节奏没漂、停服后能看出补跑 |
| `duration_ms` | 整轮耗时 | 对照 TC-33「100 条单轮 <5s」 |
| `failure_streak` | 连续失败轮数 | 故障演练时肉眼可见退避 |
| `processed/skipped/failed` | 服务端原样返回 | 证明扣分只发生一次、跳过是并发而非丢单 |

**局限**：真正的「预约截止 → 被处理」延迟需要服务端返回最早截止时间，现有 `BatchResult` 没有该字段，因此 `expiry_lag_seconds` 按「巡检滞后」定义，不臆造。

## 行为说明

- **排水**：单轮内循环调接口，直到 `processed < limit` 或达到轮次上限。终止条件只看 `processed`——`skipped`（版本冲突）与 `failed`（单条异常）状态没变，下一轮还会被扫到，拿它们判停会死循环。\n- **接口相互独立**：一轮里 `expire` 与 `complete` 各自捕获异常，一个失败仍会把另一个调完，最后统一交给调度器退避。
- **退避**：连接拒绝、超时、非 2xx（含 401/4xx）统一按 30s→60s→120s→240s→300s 指数退避，默认不抖动；进程不退出，恢复成功后立刻回到 30 秒节奏。401/4xx 仍会额外打 `auth_failed`/`config_error` 提示检查配置。
- **停机**：Ctrl+C / `systemctl stop` 后先打完 `event=stop`，2 秒内退出。
- **补跑**：启动首轮最多 20 批，重启后按服务端扫描结果自动补齐，不需要本地游标。

## 故障分类

| 情形 | 分类 | 动作 |
|---|---|---|
| 连接拒绝 / 读超时 | `CONNECT` / `TIMEOUT` | 指数退避 |
| HTTP 5xx / 429 | `HTTP_5XX` | 指数退避（另一个接口照常调用） |
| HTTP 401/403 | `HTTP_401` | 指数退避，日志 `event=auth_failed` 提示检查令牌 |
| 其他 4xx | `HTTP_4XX` | 指数退避，日志 `event=config_error` |
| 200 但 `code != OK` | `BUSINESS` | 按失败计数，下一轮重试 |
| 响应缺字段/非 JSON | `PARSE` | 按失败计数，下一批继续 |

## 验证

```powershell
# 单元测试：60 个用例，不连数据库
mvn -B -ntp -pl seatkeeper-guardian test

# 冒烟：超期释放、只扣一次、自动完成（需服务与库）
pwsh -File .\scripts\smoke-member5.ps1 -Mode Native

# 故障演练：停服务、停守护、100 条批量、错误 Token
pwsh -File .\scripts\drill-member5.ps1 -Case All -Mode Native -WaitSeconds 120
```

实测结果见 [成员5验证记录](../docs/成员5验证记录.md)。

## 常驻

Windows（需管理员 PowerShell）：

```powershell
pwsh -File .\scripts\install-guardian-service.ps1 -Action install -NssmPath C:\tools\nssm\nssm.exe -JavaHome $env:JAVA_HOME
pwsh -File .\scripts\install-guardian-service.ps1 -Action status
pwsh -File .\scripts\install-guardian-service.ps1 -Action remove
```

Linux：见 [deploy/guardian.service](../deploy/guardian.service)。

## 常见故障

| 现象 | 排查 |
|---|---|
| 日志 `event=auth_failed` | `INTERNAL_TOKEN` 与服务端 `app.internal.token` 不一致（≥16 字符） |
| 日志 `event=backoff reason=CONNECT` | B 机到 A 机 8080 不通；先 `curl` 健康检查，再查防火墙 |
| 一直 `processed=0` | 服务端没有到期数据；检查时钟与时区（判定以服务端时间为准） |
| 服务重启后漏处理 | 不需要补游标：下一轮按截止时间重新扫描，最多晚一个巡检间隔 |
