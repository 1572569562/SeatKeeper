# 通知网关 WebSocket 协议（W6）

状态：**已实现并通过验收演练**（2026-12-14，网关 `feature/member6-gateway-ws`）。
适用对象：成员 2（JavaFX 学生端）、成员 5（守护节点）、联调同学。

WebSocket 与 HTTP 轮询（W4/W5）共用同一份会话存储：客户端二选一即可，不必同时跑。
连接进来先补发一次离线积压，之后有新通知就推；心跳负责清理“假在线”。

---

## 1. 建立连接

```
ws://<D机地址>:8082/ws/notifications?userId=10001&clientId=client-abc&afterId=10042
```

| 参数 | 必填 | 说明 |
|---|---|---|
| `userId` | 是 | 正整数；与会话的 `userId` 一致，**必须来自登录响应**（`LoginVO.userId`） |
| `clientId` | 是 | 1–64 字符，客户端自生成的稳定标识（如设备号 + 进程标识） |
| `afterId` | 否 | 客户端本地记住的 `lastConfirmedId`；不传表示“从服务端会话游标继续” |

握手校验失败直接返回 HTTP 400，**不会**升级成 WebSocket：

| 情况 | 结果 |
|---|---|
| 缺 `userId` / 缺 `clientId` | 400 |
| `userId <= 0` 或非数字 | 400 |
| `afterId < 0` 或非数字 | 400 |
| `clientId` 长度 > 64 | 400 |

同一个 `userId` 下最多 3 个会话（`gateway.session.max-per-user`，默认 3）。第 4 个连接会挤掉最久没活动的那个（被挤掉的收到 4409）。

---

## 2. 帧一览

全部是 **文本帧 + UTF-8 + 单个 JSON 对象**。服务端 → 客户端 4 种，客户端 → 服务端 2 种。

| 方向 | `type` | 关键字段 | 何时发 |
|---|---|---|---|
| S→C | `ready` | `sessionId`、`afterId` | 建连成功后**第一帧**，`afterId` 是建连时服务端游标（可用来判断“补到哪了”） |
| S→C | `notifications` | `items[]`、`lastId`、`hasMore` | 有可投递的通知时；离线积压可能分多帧 |
| S→C | `ping` | `ts` | 每 `heartbeat-ms`（默认 30000） |
| S→C | `error` | `code`、`message` | 客户端发了坏帧 / 上游不可用等 |
| C→S | `pong` | `ts` | 收到 `ping` 后回；不回会在 `dead-ms`（默认 90000）后被判死 |
| C→S | `ack` | `lastConfirmedId` | 客户端把通知**展示/落库成功**后确认；服务端推进游标并回 `pong` |

### 2.1 `ready`

```json
{"type":"ready","sessionId":"df9d4291-...","afterId":10042}
```

### 2.2 `notifications`

```json
{"type":"notifications","items":[
  {"id":10043,"type":"reservation","content":"预约成功：第一阅览室 A01，08:00—10:00。","readFlag":false,"createdAt":"2026-12-14T09:00:00+08:00"}
],"lastId":10043,"hasMore":false}
```

- `items[].id` 单调递增；客户端按 `id` 去重即可。
- `lastId` = 本帧最大 id；`hasMore=true` 时服务端会自动继续补发，客户端不用额外请求。
- 客户端**不需要**再调 HTTP `GET /notifications`；收到即说明这些通知已在收件箱里。

### 2.3 `ping` / `pong`

```json
{"type":"ping","ts":1797210299351}
{"type":"pong","ts":1797210299351}
```

- 服务端每 `heartbeat-ms` 发一次；超过 `dead-ms` 没有收到任何入站帧（含 `pong`、`ack`）即发 4408 关闭并回收会话。
- 客户端应原样回 `pong`；JavaFX 客户端若用后台线程读 socket，注意别阻塞在 UI 线程。

### 2.4 `ack`

```json
{"type":"ack","lastConfirmedId":10043}
```

- 语义：**这个 id 及之前的通知都已经收到并处理**；服务端把会话游标推进到该值（只增不减）。
- 服务端回一个 `pong` 作为确认。
- 不回 `ack` 也不会重复推送（服务端已发送即推进游标），只是断线重连的续点会稍旧一些（最多重复几条，不会丢）。

### 2.5 `error`

```json
{"type":"error","code":"BAD_FRAME","message":"帧不是合法 JSON"}
```

| `code` | 含义 | 客户端处理 |
|---|---|---|
| `BAD_FRAME` / `UNKNOWN_FRAME` | 发的不是 JSON 或不认识的 `type` | 修代码；连接不会断 |
| `UPSTREAM_UNAVAILABLE` | 网关读不到预约服务的通知（8080 挂了/超时） | 连接保留，等服务恢复后自动继续推 |

---

## 3. 断线重连与补发（核心语义）

一句话：**at-least-once**。客户端只需要持久化一个 `lastConfirmedId`。

| 场景 | 服务端行为 |
|---|---|
| 客户端 90 秒内重连（WS TTL） | 会话还在；带 `afterId` 时若小于服务端游标则**回退游标**到 `afterId`，从该点重发（可能重复，不会丢） |
| 会话已过期 / 网关重启 | 新建会话；带 `afterId` 就从该点补，之前的由 MySQL 里补 |
| 同一 `clientId` 再连 | 旧连接被 4409 顶掉，新连接从 `afterId`（或旧会话游标）继续 |
| 静默超时 | 4408 关闭；重连时带 `afterId` 即可续上 |

回退游标的条件是 `afterId < 服务端游标`（`GatewaySession.rewindCursor`）；带一个比游标更旧的 `afterId` 最多导致客户端收到重复的几条，按 `id` 去重即可。

**客户端收到通知后的推荐顺序**：先把 `items` 落库/展示 → 更新本地 `lastConfirmedId = lastId` → 再发 `ack`。这样即使 ack 丢了，重连也不会丢消息。

---

## 4. 关闭码

| 关闭码 | 原因 | 客户端该做什么 |
|---|---|---|
| `4408` | `HEARTBEAT_TIMEOUT`：`dead-ms` 内没有任何入站帧 | 重连（带 `afterId`） |
| `4409` | `REPLACED_BY_NEW_CONNECTION`：同 `clientId`/超 `max-per-user` 被挤掉 | 说明别处开了新连接；不要自动重连抢 |
| `4500` | `SEND_FAILED`：连续 3 次发送失败 | 重连 |
| `1001` / 正常关闭 | 服务端停机 | 重连 |

---

## 5. 配置

`seatkeeper-gateway/src/main/resources/application.yml` → `gateway.ws`：

| 配置 | 环境变量 | 默认 | 说明 |
|---|---|---|---|
| `heartbeat-ms` | `GATEWAY_WS_HEARTBEAT_MS` | 30000 | 心跳间隔 |
| `dead-ms` | `GATEWAY_WS_DEAD_MS` | 90000 | 判死阈值 |
| `ttl-seconds` | `GATEWAY_WS_TTL_SECONDS` | 90 | WS 会话空闲回收时间 |
| `max-send-failures` | — | 3 | 连续发送失败上限，超过关 4500 |
| `send-timeout-ms` | — | 3000 | 单帧发送超时 |

会话上限 `gateway.session.max-per-user`（默认 3）对 HTTP 与 WS 一致。

---

## 6. 自测（不需要真客户端）

```powershell
# 起栈（MySQL + 8080 + 8082）
cd 'D:\Software Engineering\软件工程大实验'; .\start-local-stack.ps1

# 三场景演练：不串号 / 断线补发 / 心跳判死
cd 'D:\Software Engineering\SeatKeeper'
pwsh -File scripts/simulate-ws-clients.ps1 -Scenario isolation
pwsh -File scripts/simulate-ws-clients.ps1 -Scenario reconnect
# 心跳场景需要把网关调短：GATEWAY_WS_HEARTBEAT_MS=5000、GATEWAY_WS_DEAD_MS=15000 后重启 8082
pwsh -File scripts/simulate-ws-clients.ps1 -Scenario heartbeat -WaitSeconds 40
```

手工验证（任意 WebSocket 工具）：

```
ws://127.0.0.1:8082/ws/notifications?userId=10001&clientId=manual-1
→ 先收 {"type":"ready",...}，再收 {"type":"notifications",...}
```

---

## 7. 限制与后续

- 会话存在**内存**里：网关单实例、重启后靠客户端 `afterId` 续；多实例部署（W7 之后）需要把“谁在线”抽出去，本期不做。
- 目前**没有鉴权**：`userId` 由客户端自报，和 HTTP 会话接口一致，属于内网演示形态（W5 文档 §8 已说明）。
- `items` 里是通知快照（`NotificationVO`），不含预约详情；详情仍走服务端 HTTP 接口。
- W7 的 docker-compose/NSSM 不动本协议；上线时把 `ws://` 换成反向代理下的 `wss://` 即可，帧格式不变。
