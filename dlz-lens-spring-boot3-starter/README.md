# Lens Spring Boot 3 Starter

Boot 3 业务应用的采集与后台上报入口（Java 17+、Jakarta EE）。页面、查询、分析和持久化由独立 Admin 提供。

- [依赖与快速接入](../docs/02-快速开始/快速接入.md)
- [配置与组件开关](../docs/06-参考手册/配置参考.md)
- [AI 助手与 MCP](../docs/05-AI辅助排障/README.md)

## 设计思路

与 [Spring Boot 2 Starter](../dlz-lens-spring-boot-starter/README.md) 共用同一套设计与装配逻辑，差异只在 Jakarta 适配与 Spring 6 / Boot 3 兼容：

1. **共享源码，构建期生成 Jakarta 版本**：Web/Servlet 桥接实现（`WebTraceFilter`、`StoryEntryInterceptor`、`MdcWebTraceFilter`、`BusinessResultAdvice`、`LensClientAutoConfiguration.WebConfiguration` 等）以 Boot 2 Starter 的共享源码为准；本模块在构建阶段生成 `javax.servlet` → `jakarta.servlet`、`javax.annotation` → `jakarta.annotation` 的源文件后再编译。修改桥接逻辑时应编辑共享源码，并同时验证两个 Starter。
2. **相同的自动配置与能力探测**：主自动配置、`LensEnvironmentPostProcessor`、`CaptureConditions` 类名/方法签名探测、`CaptureIntegrationRegistry` 状态机、`GuardedCapturePostProcessor` 保护、各插件自动配置（JDBC/MyBatis/HTTP/Redis/Logback）、任务与业务方法 AOP、路由登记均与 Boot 2 语义一致。
3. **Boot 3 / Spring 6 兼容点**：
   - Servlet/注解使用 `jakarta.*` 命名空间；
   - HTTP 插件与 Starter 使用 Spring 6 的 `ClientResponse#rawStatusCode()`（整型签名在 Spring 5/6 一致），Feign/OkHttp 等可选依赖仍为 provided；
   - 依赖管理切换到 `spring-boot-dependencies` 3.2.x 与 MyBatis-Spring 3.x。
4. **相同的失败隔离与启动约定**：缺失可选库、配置非法、端点畸形或采集初始化异常只降级并提示，不阻止业务启动；告警不输出凭据值。

## 模块内容

- 主源码由共享源码在 `generate-sources` 阶段生成（位于 `target/` 下，不手工维护）；
- 资源：自动配置注册（`AutoConfiguration.imports` / `spring.factories`）与配置元数据；
- 测试：验证 Jakarta 上下文启动、采集隔离，以及 Spring 6 `WebClient` 的响应结束与远程上报。

## 测试

```bash
mvn -pl dlz-lens-spring-boot3-starter -am test
```

覆盖：`DlzLensBoot3ContextTest`（Jakarta 远程/本地模式与必填配置）、`CaptureIsolationTest`（缺失依赖/关闭开关/畸形配置不影响业务启动）、`WebClientRemoteReportingTest`（Spring 6 WebClient 响应证据完成并上报）。
