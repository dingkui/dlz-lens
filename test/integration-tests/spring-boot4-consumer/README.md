# spring-boot4-consumer

模拟已有 Boot 4 + JDBC Web 应用，只添加 `top.dlzio:dlz-lens-spring-boot4-starter:0.9.1`。验证自动装配、DataSource 包装、请求标识与采集故障隔离；业务应用不提供 Admin 页面/API。

执行 `mvn -Pverification -pl test/integration-tests/spring-boot4-consumer -am test`。Boot 4 最小非 Web 场景见 `spring-boot4-minimal-consumer`；真实后台上报与浏览器端到端验证当前由 `test/admin-ui/e2e/remote-starters.cjs` 覆盖 Boot 2 / Boot 3 Demo。
