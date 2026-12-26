# spring-boot3-consumer

模拟已有 Boot 3 + JDBC Web 应用，只添加 `top.dlzio:dlz-lens-spring-boot3-starter:0.9.2`。验证自动装配、DataSource 包装、请求标识与采集故障隔离；业务应用不提供 Admin 页面/API。

执行 `mvn -Pverification -pl test/integration-tests/spring-boot3-consumer -am test`。真实后台上报、Admin 持久化和浏览器验证见 `test/admin-ui/e2e/remote-starters.cjs`。
