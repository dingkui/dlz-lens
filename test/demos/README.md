# Lens 业务演示

按场景选择应用。五个 Demo 都独立运行，统一向 Admin 上报。

| 应用 | 端口 | 示例 |
| --- | --- | --- |
| [MyBatis Web](springboot-mybatis-web/README.md) | 8081 | SQLite、Mapper XML、HTTP 客户端、异常 SQL |
| [DLZ DB Web](springboot-dlzdb-web/README.md) | 8082 | 初始化样本、分页、N+1、事务与逻辑删除 |
| [MyBatis Standalone](springboot-mybatis-standalone/README.md) | 8083 | H2 内存库，启动后自动查询三次 |
| [Boot 2](remote-spring-boot2-demo/) | 8084 | 远程上报、SQL 和事务 |
| [Boot 3](remote-spring-boot3-demo/) | 8085 | 远程上报、SQL 和后台任务 |

## 运行

在仓库根目录执行 mvn -Pverification clean package。按[部署指南](../../deploy/README.md)启动独立 Admin。PowerShell 示例使用本机 Admin 默认端口 8090。

    $env:DLZ_LENS_SERVER_URL = 'http://127.0.0.1:8090'
    $env:DLZ_LENS_TOKEN = '<与 Admin 相同的上报凭据>'
    java -jar test/demos/springboot-mybatis-web/target/springboot-mybatis-web-0.9.2.jar

在 Admin 按应用名筛选运行记录，用业务响应头 X-DLZ-Story-Id 定位现场。跨进程验证见 [Admin 页面回归](../admin-ui/README.md)。

三个数据库示例仅供本机演示，默认监听 127.0.0.1。请在独立工作目录运行，使用示例数据。不要连接业务数据库。两个 Web 示例的 Admin 快捷链接默认指向本机 8090，其他部署地址请手动打开。
