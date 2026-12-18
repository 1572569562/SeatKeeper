# SeatKeeper 学生端

成员 1、2 共同维护。使用 JDK 17 和 JavaFX 21，默认进入本地模拟模式。已有安装包时可直接按[安装与卸载说明](../docs/学生端安装与卸载.md)操作。

## 从源码运行

在仓库根目录执行。下例适用于 Apple Silicon Mac。Intel Mac 使用 `mac`，Linux x64 使用 `linux`，Windows x64 使用 `win`（模块默认值）。

```sh
mvn -pl seatkeeper-client -Djavafx.platform=mac-aarch64 test
mvn -pl seatkeeper-client -Djavafx.platform=mac-aarch64 javafx:run
```

用模拟账号 `20230101 / 123456` 登录。可以切换楼层和时段、选座、预约、查看二维码、输入座位码签到或取消待签到预约。模拟模式不依赖数据库，重启程序后还原初始数据。

## 连接真实服务

在用户目录下创建 UTF-8 文件 `.seatkeeper/client.properties`，将示例地址替换为预约服务和通知网关的地址，然后重启程序。请使用真实服务的联调账号。

```properties
api.mode=rest
api.baseUrl=http://127.0.0.1:8080
gateway.baseUrl=http://127.0.0.1:8082
gateway.enabled=true
```

仅启动预约服务时可设 `gateway.enabled=false`。登录后先同步通知，再连接 WebSocket。网关中断期间自动轮询，预约和签到仍由预约服务处理。

- [接口、界面规则及限制](../docs/学生端说明.md)
- [四机配置、启动参数和打包](../docs/学生端安装与卸载.md)
- [学生端自测清单](../docs/学生端自测清单.md)
- [成员 2 验证记录与复现命令](../docs/成员2验证记录.md)
