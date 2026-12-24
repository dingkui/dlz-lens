# Boot 2 演示项目

这是一个普通业务应用：Lens 依赖只有 `dlz-lens-spring-boot-starter:0.9.0`，不引入 Console、Admin、dlz-db 或 SQLite。业务的 Web、JDBC、H2 由应用自己提供。采集数据推送到同一个独立 `dlz-lens-admin`。

运行需要 Java 8+（完整源码构建使用 JDK 17）。默认业务端口 8084；H2 业务库在内存中，重启重新初始化。最终证据由 Admin 保存，`target/data/boot2-spool` 仅缓存尚未送达的批次。

## 构建和运行

先按[快速接入](快速接入.md)用 Docker 或 Docker Compose 启动 Admin。然后在 Lens 仓库根目录用 JDK 17 构建演示应用。

    mvn -Pverification -pl test/demos/remote-spring-boot2-demo -am package

以下示例使用本机试用凭据。如果已更改 Admin 的上报 Token，请替换对应值。

PowerShell 中配置业务进程并启动：

```powershell
$env:DLZ_LENS_TOKEN = 'dlz2026'
$env:DLZ_LENS_SERVER_URL = 'http://127.0.0.1:8090'
java -jar test/demos/remote-spring-boot2-demo/target/remote-spring-boot2-demo-0.9.0.jar
```

`DLZ_LENS_SERVER_URL` 可省略以使用默认同机地址；跨主机时改为实际 Admin 的根地址。`DLZ_LENS_TOKEN` 必填，客户端不使用 Admin 的浏览器账号密码。

## 验证真实业务

```shell
curl -i http://localhost:8084/api/products
curl -i http://localhost:8084/api/products/repeated-reads
curl -i http://localhost:8084/api/errors/sql
curl -i -X POST http://localhost:8084/api/products/1/reserve
curl -i -X POST "http://localhost:8084/api/products/1/reserve?fail=true"
```

Windows 使用 `curl.exe`。响应中的 `X-DLZ-Story-Id` 可以在 Admin 请求页定位实例。正常查询返回两件商品；重复读产生六次 SQL；故障与回滚接口预期返回 500；成功预留库存减一，失败预留库存保持不变。

业务进程的 `/lens/` 与 `/lens/api/auth-status` 返回 404。进入 Admin 的 `/lens/`，可按 `lens-remote-boot2-demo` 区分来源。Boot 2、Boot 3 Demo 可以同时连接同一个 Admin。

测试使用独立临时 HTTP 接收器检查真实压缩推送、Token、SQL 和完成通知，并验证业务事务和无 Console 服务端依赖；实际独立 Admin 联通还需要启动三个进程验收。

详细配置及断线恢复见 [远程模式快速开始](快速接入.md)。

