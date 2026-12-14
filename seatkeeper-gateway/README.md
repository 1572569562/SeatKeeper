# seatkeeper-gateway · 通知网关

独立进程，固定端口 **8082**；不直连数据库，通过 service 的内部接口增量读取通知，不写任何业务表。

> 设计说明（会话结构、游标方案、7 个边界、决策记录）：[docs/design/2026-11-17-member6-gateway-session-cursor.md](../docs/design/2026-11-17-member6-gateway-session-cursor.md)

## 构建

在仓库根目录：

```cmd
mvn -q -DskipTests package
```

只构建本模块：

```cmd
mvn -q -DskipTests -pl seatkeeper-gateway -am package
```

产物：`seatkeeper-gateway/target/seatkeeper-gateway.jar`

## 启动

```cmd
cd seatkeeper-gateway
start-gateway.bat
```

或：

```cmd
java -jar seatkeeper-gateway/target/seatkeeper-gateway.jar --server.port=8082
```

## 验证

```cmd
curl http://localhost:8082/actuator/health
:: {"status":"UP",...}

curl http://localhost:8082/api/v1/gateway/ping
:: {"service":"seatkeeper-gateway","status":"UP","port":8082,...}
```

## W4：轮询与投递（已实现）

网关每 2 秒按会话游标调用一次 service 的内部接口，把新通知投进各在线会话的收件箱；客户端用 `afterId`
确认已收，网关只在客户端确认后才从收件箱移除（at-least-once，重复比丢好）。

### 对外接口（端口 8082）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/gateway/sessions` | body `{"userId":10001,"clientId":"javafx-c1","afterId":10008}`；同 `clientId` 重连复用同一会话；`afterId` 可选（W5 断点续拉） |
| GET | `/api/v1/gateway/notifications?sessionId=&afterId=&limit=` | `afterId` 必填（游标由客户端持有）；返回 `items/lastId/hasMore/overflow` |
| GET | `/api/v1/gateway/backlog?userId=&afterId=&limit=` | 无状态补拉：直接读 service，不建会话、不动游标（W5） |
| GET | `/api/v1/gateway/sessions/{sessionId}` | 会话状态（`lastDeliveredId`、收件箱条数、是否 overflow） |
| DELETE | `/api/v1/gateway/sessions/{sessionId}` | 关闭会话 |

语义约定：

- 同一用户第 5 个会话会把最久未活跃的踢掉，被踢会话后续请求返回 **410 `SESSION_EVICTED`**，客户端应重新建会话并从自己的 `afterId` 续拉。
- `afterId` 大于网关已投递游标时记 `cursor_ahead` 告警但不阻断（客户端换机、重置演示数据后会出现）。
- 收件箱容量 200；满后置 `overflow=true` 并暂停推进该会话游标，客户端按 `afterId` 拉走后自动恢复。
- 上游失败返回 **502 `UPSTREAM_FORBIDDEN`**（令牌不一致）/ **503 `UPSTREAM_UNAVAILABLE`**，**不会**伪装成空列表。

### 配置（环境变量可覆盖）

| 配置 | 环境变量 | 默认 |
|---|---|---|
| `gateway.service.base-url` | `GATEWAY_SERVICE_BASE_URL` | `http://127.0.0.1:8080` |
| `gateway.service.internal-token` | `INTERNAL_TOKEN` | `dev-internal-token-change-me` |
| `gateway.poll.interval-ms` | `GATEWAY_POLL_INTERVAL_MS` | `2000` |
| `gateway.session.ttl-seconds` | — | `300` |
| `gateway.session.max-per-user` | — | `4` |
| `gateway.session.inbox-capacity` | — | `200` |

### 测试

```cmd
mvn -B -ntp -pl seatkeeper-gateway -am test
:: Tests run: 28, Failures: 0, Errors: 0
```

端到端冒烟（需 MySQL/8080/8082 已起；默认会插入一条测试通知并用本次唯一的 `clientId` 建会话，
可反复执行；加 `-SkipInsert` 只验证已有积压）：

```powershell
pwsh -File .\scripts\smoke-member6-w4.ps1
:: W4 SMOKE PASS
```

模拟客户端（W5，按真实调用顺序走"建会话→轮询→确认落盘→断线→重连"）：

```powershell
# 断线 5 秒且期间产生一条通知，重连后补上、不重复
pwsh -File .\scripts\simulate-member2-client.ps1 -Reset -StopAfter 1 -InterruptSeconds 5 -InsertDuringInterrupt
:: 本次收到 4 条，重复 0 条，重连 1 次，最终断点 10008
```

验证记录：[docs/成员6验证记录.md](../docs/成员6验证记录.md)

## W5：断点续拉与断线重连（已实现）

W4 只保证“在线时能收到”。W5 补的是“会话没了也能续上”：客户端只持久化一个 `lastConfirmedId`，
三种断线都从该点恢复，已确认的不重复、未确认的不丢。

| 断线原因 | W4 行为 | W5 行为 |
|---|---|---|
| 客户端关闭超过 5 分钟（TTL） | 404 `SESSION_NOT_FOUND` | 404 响应带 hint；客户端带 `afterId` 重建会话即续上 |
| 网关进程重启（会话在内存） | 会话全丢 | 同上；通知在 MySQL 里，由 `afterId` 决定补到哪 |
| 第 5 个会话挤掉旧会话 | 410 `SESSION_EVICTED` | 同上 |

设计要点：

- **续点由客户端自报**：`POST /sessions` 的 `afterId` **只增不减**（小于当前游标时仅刷新 `lastActiveAt`），
  所以客户端谎报或重放都不会让游标倒退；前进时记 `session_resumed`，新建带续点记 `session_created_resumed`。
- **无状态补拉** `GET /api/v1/gateway/backlog`：不建会话、不动游标，给“刚启动先看一眼”的场景用。
- **404/410 不是致命错误**：两者响应体都提示“请带本地 afterId 重新 POST /sessions 续上”。
- 客户端接入细节（伪代码、Java 片段、错误码处理）：[docs/网关客户端接入.md](../docs/网关客户端接入.md)。

## W6：WebSocket 实时推送（已实现）

W4/W5 的客户端每 2 秒问一次“有新通知吗”；W6 换成**有就推**：客户端一条长连接连到
`ws://<D机>:8082/ws/notifications`，建连先补发离线积压，之后新通知直接推下去。

- 握手参数 `userId`、`clientId`、可选 `afterId`；帧类型 `ready / notifications / ping / pong / ack / error`。
- 与 HTTP 轮询共用会话存储：`gateway.session.max-per-user`（默认 3）、WS 会话空闲 TTL 90 秒。
- 心跳 `heartbeat-ms`（30s）/ 判死 `dead-ms`（90s），超时发 4408 并回收会话；同 clientId 顶号 4409。
- 断线补发：重连带 `afterId`，小于服务端游标就回退重发，**at-least-once**，客户端按 id 去重。
- 协议细节：[docs/网关WebSocket协议.md](../docs/网关WebSocket协议.md)。

验收（2026-12-14，`scripts/simulate-ws-clients.ps1`，三场景全过）：

| 场景 | 断言 | 结果 |
|---|---|---|
| isolation | 用户 A 的 3 个连接都收到 3 条；用户 B 的 3 个连接一条都收不到 | PASS |
| reconnect | 断线前收到 1 条；断线期间 1 条；带 afterId 重连只补 1 条、不重复 | PASS |
| heartbeat | 不回 pong，17s 后（5s 心跳 / 15s 判死配置）收到 4408 并回收会话 | PASS |

日志：`软件工程大实验/测试记录/logs/2026-12-14_w6_ws-drills.log`。

## 约定

| 项 | 值 |
|---|---|
| 端口 | 8082（不与 A 机 8080/8081 冲突） |
| 基础包 | `cn.edu.stu.seatkeeper.gateway` |
| 健康检查 | `/actuator/health` |
| 存活探针 | `/api/v1/gateway/ping` |
| 数据访问 | 只读内部接口 `/api/v1/internal/notifications`（不直连 MySQL） |

## 周计划

| 周 | 内容 |
|---|---|
| W1 | 模块骨架、独立进程、8082、健康检查 |
| W2 | 会话结构 + lastId 游标设计（已完成，见上方设计说明） |
| W3 | 部署到 D 机，C 机可访问 |
| W4 | 2 秒轮询内部通知接口，投递给在线会话（A0）——已完成，见上节 |
| W5 | afterId 补拉 + 断线重连联调——已完成，见上节 |
| W6 | WebSocket 实时推送（A1）——已完成，见上节 |
| W7 | docker-compose / NSSM / CI |
| W8 | 停网关演练 + 部署手册 |
