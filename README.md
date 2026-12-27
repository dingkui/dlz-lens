# DLZ Lens 0.9.2

**从一次 Java 请求，追到它执行的 SQL、下游调用和源码位置。**

一个订单接口突然变慢，时间花在数据库还是远程服务？接口返回 200，为什么订单却没有写入？DLZ Lens 把一次执行里的 SQL、事务、HTTP 调用和异常放在同一条时间线上。找到出问题的请求，就能沿着它查看当时发生了什么。

**一个 Docker 镜像启动控制台，一个 Starter 接入 Spring Boot，两个环境变量开启上报。** 业务应用无需新增 Lens YAML。Admin 自带 SQLite，本机试用无需单独部署数据库。

| 你想查什么 | 在 Lens 里怎么查 |
| --- | --- |
| 哪次请求失败了？ | 打开「问题排查」看异常摘要，点击次数查看同类执行，也可以粘贴响应头中的现场 ID。 |
| 同一个接口为什么有时快、有时慢？ | 在「业务分析」里按故事查看不同执行路径，打开具体案例，检查重复 SQL、事务回滚和慢调用。 |
| 这个问题修好了吗？ | 收藏修改前的执行，用相同输入重跑，点击「验证修改」对照步骤、耗时、SQL 次数和异常。 |
| 怎么让 AI 看懂故障现场？ | 复制排障材料，或让 AI 通过 MCP 按业务入口检索相关案例，对照代码调查。 |

## 1. 启动 Admin

**已有源码**时，在仓库根目录运行[源码版 Compose](deploy/docker-compose.build.yml)。Docker 会编译 Admin、构建本地镜像并等待服务就绪。宿主机无需安装 JDK 或 Maven。

```bash
docker compose -f deploy/docker-compose.build.yml up -d --wait
```

**已有发布镜像**时，可以直接运行下面的命令。三种启动方式任选一种。

```bash
docker run -d --name dlz-lens-admin -p 127.0.0.1:8090:8090 -v dlz-lens-data:/app/data dlz4/dlz-lens-admin:0.9.2
```

使用 Docker Compose 时，下载 [docker-compose.yml](deploy/docker-compose.yml)，在文件所在目录执行以下命令。Linux 上请确保容器用户 UID 10001 可以读写该目录下的 `./data`。

```bash
docker compose up -d
```

打开 [Lens 控制台](http://127.0.0.1:8090/lens/)，用 `lens` / `dlz2026` 登录。在首页找到 `lens-demo`，点击「最近问题」查看一次写入后回滚的执行。详见[工作台使用指南](docs/03-使用指南/工作台.md)。

> **仅限本机试用。** 控制台密码、上报 Token、MCP 只读 Token 默认均为 `dlz2026`。Admin 启动后会对每个仍在使用默认值的凭据输出一条 WARN。接入真实数据前，请分别设置 `DLZ_LENS_PASSWORD`、`DLZ_LENS_TOKEN` 和 `DLZ_LENS_MCP_READ_TOKEN`，使用三个不同的值。客户端只需要上报 Token。
>
> **SQL 数据范围。** 新客户端默认上报绑定值和内联常量，运行记录的执行时间线可直接复制还原的 SQL。生产数据可能进入缓冲文件与明细库。要隐藏这些值，在业务应用同时设置 `DLZ_LENS_CAPTURE_PARAMETERS=false` 和 `DLZ_LENS_MASK_SQL_LITERALS=true` 后重启。

## 2. 接入 Spring Boot

在业务应用的 `pom.xml` 中添加一个 Starter。以下示例适用于 **Spring Boot 3**；**Spring Boot 4** 请把 artifactId 换成 `dlz-lens-spring-boot4-starter`，**Spring Boot 2** 请换成 `dlz-lens-spring-boot-starter`。

```xml
<dependency>
    <groupId>top.dlzio</groupId>
    <artifactId>dlz-lens-spring-boot3-starter</artifactId>
    <version>0.9.2</version>
</dependency>
```

如果 Maven 仓库暂时解析不到 `0.9.2`，请用 JDK 17 在 **Lens 源码根目录**执行 `mvn clean install`，然后重新加载业务项目的 Maven 依赖。默认构建只安装客户端 SDK。

在业务进程的启动环境中设置以下两项，然后重新构建并启动应用。使用 IDE 时，把它们填入运行配置的环境变量。

Linux / macOS

```bash
export DLZ_LENS_SERVER_URL=http://127.0.0.1:8090
export DLZ_LENS_TOKEN=dlz2026
```

Windows PowerShell

```powershell
$env:DLZ_LENS_SERVER_URL = 'http://127.0.0.1:8090'
$env:DLZ_LENS_TOKEN = 'dlz2026'
```

上面的地址适用于业务应用与 Docker 在同一台宿主机的情况。业务应用也在容器内时，请使用两个容器所在网络中可达的 Admin 地址，详见[快速接入](docs/02-快速开始/快速接入.md)。

## 3. 查看第一条运行记录

1. 调用一个会查询数据库的业务接口，例如查询订单详情。
2. 在「执行跟踪」选择业务应用，默认名称取自 `spring.application.name`。也可以复制响应头 `X-DLZ-Story-Id` 精确查找。
3. 打开案例查看 SQL、耗时、事务和调用位置。再进入「业务分析」，看这个入口有哪些不同的执行路径。

没有现成业务项目？可以运行[五个演示应用](test/demos/README.md)。要观察 Worker 的定时任务、事件和消息消费，额外设置 `DLZ_LENS_TASKS_ENABLED=true`，参见[后台任务接入](docs/03-使用指南/后台任务与AI排障.md)。

## 让 AI 带着现场查代码

在右上角「工具 → 连接 AI 助手」生成配置。Admin 提供原生 MCP 服务，默认地址为 `http://127.0.0.1:8090/lens/mcp`。给助手配置独立的只读 Token 后，可以这样提问：

> 找到订单查询入口，比较同一版本下一个正常案例和一个慢案例。列出多执行的 SQL、调用位置和耗时，再结合本地代码说明可能的原因。缺少的证据请单独列出。

## 继续阅读

- [完整文档目录](docs/README.md)
- [最小接入与五个 Demo](docs/02-快速开始/快速接入.md)
- [配置、组件开关与故障边界](docs/06-参考手册/配置参考.md)
- [原生 MCP 与 OpenCode 2 配置](docs/05-AI辅助排障/README.md)
- [架构与开发测试](docs/07-开发指南/架构与开发.md)
- [测试、Demo 与基准工程](test/README.md)
- [协议与上报确认](docs/06-参考手册/通信协议.md)
- [持久化与备份](docs/06-参考手册/持久化与备份.md)
- [插件开发规范](docs/07-开发指南/插件开发指南.md)
- [版本记录](CHANGELOG.md)

## 许可证

DLZ Lens 使用 [Apache License 2.0](LICENSE)。
