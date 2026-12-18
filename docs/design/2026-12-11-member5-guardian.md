# 守护节点 · 设计与决策记录

> 成员 5 ｜ 2026-12-11 ｜ 状态：**已实现并通过本机冒烟与故障演练**
> 模块：`seatkeeper-guardian` ｜ 机器 B ｜ 无入站端口

## 1. 范围

| 守护节点负责 | 守护节点不负责 |
|---|---|
| 每 30 秒调用 `expire-batch` / `complete-batch` | 预约、签到、扣分、限制期的业务规则（成员 3） |
| 失败退避、失败计数、补跑 | 任何业务表写入（手册 2.1 铁律 1） |
| 单行日志与巡检指标 | 通知投递（成员 6）、数据库结构（成员 4） |
| B 机常驻与开机自启 | 客户端界面 |

接口契约：`POST /api/v1/internal/reservations/expire-batch`、`.../complete-batch`，头 `X-Internal-Token`，body `{"limit":100}`，返回 `processed/skipped/failed`（`contracts/openapi.yaml:539,562`）。

## 2. 决策

| 编号 | 决策 | 理由 |
|---|---|---|
| D1 | 纯 Java（JDK17 + HttpClient + Jackson + JUL），不进 Spring 容器 | 手册写「纯 Java」；少一层运行时，B 机部署简单 |
| D2 | 轮询而非事件/长连接 | 服务端以「截止时间」为条件扫描，天然幂等；守护节点不需要知道预约何时创建 |
| D3 | 不持久化任何进度，不建本地状态表 | 重启后由服务端重新扫描补齐；本地游标只会有「漏处理」或「重复处理」两种坏结局 |
| D4 | 单轮终止条件只看 `processed < limit` | `skipped`/`failed` 的记录状态未变，下一轮还会被扫到；用它们判停会自旋 |
| D5 | 启动首轮放宽到 20 批 | 重启后尽快补完积压；平时 5 批防止长尾拖住调度 |
| D6 | 两个接口互相独立：一个失败仍把另一个调完，最后统一退避 | 外部工作单明确要求「一轮里某个接口失败，不要影响另一个接口的调用」 |
| D7 | 401/4xx 也走同一套退避，进程不退出，另打提示 | 工作单要求非 2xx 一律按 30/60/120/240/300 退避；打 `auth_failed` 提示改配置 |
| D8 | `expiry_lag_seconds` 定义为「巡检滞后」 | 当前 `BatchResult` 没有最早截止时间字段；不臆造真延迟，把局限写进 README |
| D9 | 日志用 `event=... k=v` 单行 | 便于 grep、录屏与贴 issue；异常只打类名与消息 |
| D10 | Windows 用 NSSM + 宿主脚本，Linux 用 systemd | 宿主脚本在启动时读 `.env`，密钥不写进服务注册表 |

## 3. 一轮的流程

```text
tickStart
  ├─ drain(expire-batch)   最多 maxRounds 批，processed < limit 停
  ├─ drain(complete-batch) 同上；expire 传输失败则跳过
  ├─ 成功：streak=0，记 round 日志（含 lag）
  └─ 失败：streak++，按 Reason 退避，记 backoff / auth_failed
```

## 4. 幂等

- 服务端每条预约独立事务，状态推进用 `status + version` 条件更新，改 0 行即跳过（`BatchServiceImpl.java:124-127`）。
- `credit_log(reservation_id, reason)` 唯一键保证重复调用不产生第二条流水。
- 满 100 分时跳过加分但仍置 `COMPLETED`，避免无限重试（`BatchServiceImpl.java:154-156`）。
- 因此本进程可以「无脑重试」，不需要先查再改，也不需要分布式锁。

## 5. 边界与不做的事

1. 不引入 JDBC / MyBatis / Hikari。
2. 不判定业务规则，不计算信用分。
3. 不改 `contracts/openapi.yaml`。
4. 不改 service / gateway / admin / client 源码；只改根 `pom.xml`、`.env.example` 与文档台账。
5. 测试脚本可以造数（SQL），但造数是脚本行为，不是守护节点行为。

## 6. 验证

- 单元测试 60 个，覆盖排水终止、skipped 防自旋、错误分类、退避序列、调度停机与指标。
- 冒烟 12 项：超期释放、信用 -10、流水 1 条、重复执行不重复扣、签到后自动完成 +1。
- 演练 14 项：停服务退避补跑、停守护补跑、100 条批量、错误令牌。

详见 [成员5验证记录](../成员5验证记录.md)。
