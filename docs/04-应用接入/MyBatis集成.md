# MyBatis 集成

MyBatis 来源增强插件。通过 com.dlz.lens.protocol.plugin 为客户端补充 Mapper 来源；Spring 自动装配位于 Starter。

## 功能

- 识别 Mapper 接口类、方法名和 JVM 方法描述符。
- 定位 XML statement 的资源与 statement id。
- 支持注解 SQL、Provider SQL 和 batch 执行。
- 通过嵌套上下文把 Mapper 证据传递到 JDBC 事件，避免重复采集 SQL。
- `LensMyBatisSqlLogInterceptor` 可单独使用，输出接近 dlz-kit 的 Caller、Mapper、耗时和参数日志。

## 用法

Starter 会在 classpath 存在 MyBatis 时自动注册 `MyBatisSqlInterceptor`。通常只需保留应用原有 MyBatis 配置。

定制装配时添加依赖，并把 `MyBatisSqlInterceptor` 注册到 MyBatis `Configuration`：

```xml
<dependency>
    <groupId>top.dlzio</groupId>
    <artifactId>dlz-lens-mybatis</artifactId>
    <version>0.9.0</version>
</dependency>
```

验证接入是否正确：在 Console 打开一条 MyBatis SQL，来源应优先显示业务 Mapper 方法或 XML statement，而不是 MyBatis 框架内部类。

## 自动装配边界

仅引入本插件不会自动安装 Spring Bean。Boot 2/3 Starter 在发现 SqlSessionFactory 并成功安装后报告 MyBatis 为 ENABLED。完整采集模式中 Mapper 元数据补充到 JDBC 事实，避免一条 SQL 重复采集。

轻量 `LensMyBatisSqlLogInterceptor` 仍可手动注册；参数日志需自行配置脱敏策略，默认不采集参数。它不提供上报、故事分析或查询存储。

## 非 Spring Boot / 手工装配

纯 MyBatis 项目可手动注册：

```java
LensMyBatisSqlLogProperties properties = new LensMyBatisSqlLogProperties();
properties.setShowCaller(true);
properties.setShowMapper(true);
configuration.addInterceptor(new LensMyBatisSqlLogInterceptor(properties));
```

日志使用 `dlz-sql` logger 的 DEBUG 级别，格式包含 traceId、Caller、Mapper、耗时和 SQL。

完整客户端接入与故障排查见[配置参考](../06-参考手册/配置参考.md)。
