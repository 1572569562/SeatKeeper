# SeatKeeper 学生端（seatkeeper-client）

JavaFX 21 + JDK 17。默认使用内置 Mock 数据，服务端就绪后切 `rest` 模式即可联调。

## 运行

在**仓库根目录**执行（Windows）：

```powershell
# 编译学生端 + 跑单元测试
mvn -pl seatkeeper-client test

# 启动界面
mvn -pl seatkeeper-client javafx:run
```

只编译学生端时不需要数据库和其他模块启动。

## 数据源

`src/main/resources/client.properties`：

```properties
api.mode=mock
api.baseUrl=http://localhost:8080
```

- `mock`：内存数据，完整模拟预约 → 签到 → 超时释放 → 扣 10 分；演示账号 `20230101 / 123456`
- `rest`：调用真实服务，严格按 `contracts/openapi.yaml`

## 界面能力

- 登录、楼层/房间切换、座位网格（可用/停用，Mock 额外展示已占用/使用中）
- 预约确认（幂等键 + 按钮置灰，连点只提交一次）、409/422 中文提示
- 我的预约、签到倒计时、座位码签到、取消
- 通知中心、未读角标、断线提示

详细说明见 [docs/学生端说明.md](../docs/学生端说明.md)。
