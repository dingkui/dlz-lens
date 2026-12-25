# dlz-lens-integration-tests

发布产物消费者测试集合。这里的工程模拟已有业务系统：保留 Spring Boot、JDBC 和数据库依赖，只额外添加对应 Boot 版本的 Lens Starter，验证自动配置和传递依赖在真实应用入口中可用。可执行远程 Demo 位于 `test/demos/remote-spring-boot2-demo` 与 `remote-spring-boot3-demo`，证据发送到独立 Admin。

- `spring-boot2-consumer`：验证 Spring Boot 2 / `javax.servlet` 接入。
- `spring-boot3-consumer`：验证 Spring Boot 3 / `jakarta.servlet` 接入。
- `spring-boot4-consumer`：验证 Spring Boot 4.0 / `jakarta.servlet` 与 Spring 7 下的接入。
- `spring-boot2-minimal-consumer` / `spring-boot3-minimal-consumer` / `spring-boot4-minimal-consumer`：仅基本 Boot（去除默认日志实现）与一个 Lens Starter；没有 Web、数据库或可选客户端依赖，也不自行声明 Jackson。真实启动后向本地 HTTP 接收器发送带认证的压缩状态心跳，验证最小运行依赖、应用名回退与自定义 Admin 根路径。

- plugin-runtime 验证五个插件与 Client 的真实协作。

在项目根目录执行 `mvn -Pverification clean verify` 时会自动运行，无需单独启动服务。
