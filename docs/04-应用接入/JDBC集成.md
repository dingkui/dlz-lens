# JDBC 集成

位于 JDBC 层的通用 SQL 与事务采集插件。

## 功能

- 包装 `DataSource`、`Connection`、`Statement` 和 `PreparedStatement`。
- 记录查询、更新、DDL、批处理、成功/失败、耗时和参数摘要。
- 根据 `autoCommit`、`commit`、`rollback` 形成事务边界事件。
- 为纯 JDBC、JdbcTemplate、MyBatis 和其他基于 JDBC 的框架提供同一采集底座。

## 用法

Spring Boot 应用使用 Starter 后会自动包装 `DataSource`，无需改业务代码。非 Boot 或自定义容器可手动包装：

```java
DataSource observed = ProxyDataSource.wrap(originalDataSource, captureService);
```

其中 `captureService` 为 com.dlz.lens.protocol.plugin 的 `CaptureService`，由客户端运行时提供。

把 `observed` 作为应用实际使用的 DataSource。不要同时多次包装；可用 `ProxyDataSource.isWrapped(dataSource)` 检查。

```xml
<dependency>
    <groupId>top.dlzio</groupId>
    <artifactId>dlz-lens-jdbc</artifactId>
    <version>0.9.0</version>
</dependency>
```
