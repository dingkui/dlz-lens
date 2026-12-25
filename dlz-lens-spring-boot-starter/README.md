# Lens Spring Boot 2 Starter

Boot 2 业务应用的采集与后台上报入口（Java 8 基线、javax.servlet）。页面、查询、分析和持久化由独立 Admin 提供，Starter 只负责把采集运行时、插件适配与 Spring 容器生命周期组装起来。

- [依赖与快速接入](../docs/02-快速开始/快速接入.md)
- [配置与组件开关](../docs/06-参考手册/配置参考.md)
- [AI 助手与 MCP](../docs/05-AI辅助排障/README.md)

## 设计目标

1. **一行依赖即可接入**：自动发现 DataSource、MyBatis、HTTP 客户端、Redis、Logback 并安装采集包装，无需修改业务代码；不需要的组件按类路径和开关自动跳过。
2. **启动失败不归咎于采集**：依赖缺失、属性非法、端点畸形或采集初始化异常都只降级并告警，业务应用照常启动；告警不输出可能包含凭据的配置值。
3. **状态真实可验证**：“依赖存在”与“适配器已安装”分开记录：探测通过先记 AVAILABLE/NO_INSTANCE，包装真正生效后才记 ENABLED，失败记 DEGRADED，并随心跳批次上报给 Admin。
4. **不拥有业务资源**：只包装/追加监听器，不接管连接池、线程池、Client 的生命周期；关闭时只清理自己安装的 Appender/运行时。
5. **显式优先于隐式**：跨线程传播、后台任务故事、业务方法观测、路由登记均通过 Spring 扩展点或显式开关启用，不改变原有业务语义。

## 模块结构

| 包 | 职责 | 关键类 |
| --- | --- | --- |
| `starter.config` | 主自动配置、环境后处理、路由登记与手动埋点 | `LensClientAutoConfiguration`、`LensEnvironmentPostProcessor`、`MappingRegistration`、`LensToolsAutoConfiguration` |
| `starter.integration` | 能力探测、安装保护与状态注册 | `CaptureConditions`、`CaptureIntegrationRegistry`、`GuardedCapturePostProcessor`、`CaptureRegistryAutoConfiguration` |
| `starter.web` | Servlet 追踪、线程池传播、业务结果、入口信息 | `WebTraceFilter`、`StoryEntryInterceptor`、`TraceTaskDecorator`、`TraceTaskExecutionAutoConfiguration`、`BusinessResultAdvice`、`DataSourceBeanPostProcessor`、`MdcWebTraceFilter` |
| `starter.task` | 后台任务与业务方法 AOP | `BackgroundTaskAdvisor`、`BusinessMethodAdvisor` |
| `http` / `redis` / `logback` / `mybatis.autoconfigure` | 各插件在不同依赖组合下的装配 | `HttpAutoConfiguration`、`RedisAutoConfiguration`、`LogbackAutoConfiguration`、`LensMyBatisAutoConfiguration` |

## 核心设计思路

### 1. 启动与装配流程

```mermaid
flowchart TD
    E[EnvironmentPostProcessor<br/>补默认值/校验 server-url] --> C[LensClientAutoConfiguration<br/>@PostConstruct]
    C --> R[构建 CaptureConfig + ClientCaptureRuntime]
    R --> T{server-url 与 token 有效?}
    T -->|是| H[RemoteHttpEventTransport.start]
    T -->|否| D[集成注册表标记 client 降级<br/>业务继续启动]
    C --> W[WebTraceFilter / StoryEntryInterceptor]
    C --> J[JDBC DataSource 包装]
    C --> M[MyBatis 拦截器]
    C --> P[HTTP / Redis / Logback 自动配置]
```

- `LensEnvironmentPostProcessor` 在所有应用配置之后补低优先级默认值（enabled、app-name、build-version），并预校验 `server-url`；URL 非法时以最高优先级把 `dlz.lens.enabled` 置为 false，避免后续解析失败影响启动。
- `LensClientAutoConfiguration.init()` 用 `Binder` 手动绑定属性（绑定异常只记录属性名，不记录值/异常，防止泄露密码或 token），构建 `CaptureConfig`：数据策略全部透传，`includePackages` 未配置时默认取 Spring Boot 自动配置包，`excludePackages` 在默认排除列表上追加用户配置。随后创建 `ClientCaptureRuntime`，仅在端点与 token 都有效时才创建并启动 `RemoteHttpEventTransport`。
- 主开关 `dlz.lens.enabled=true` 控制整套自动配置；环境后处理器在配置了有效 server-url 且未显式关闭时默认开启。

### 2. 能力探测与安装保护

- `CaptureConditions` 是 SpringBootCondition：用“类名 + 方法签名/返回类型”探测（如 `ClientHttpResponse#getRawStatusCode->int` 区分 Spring 版本），只返回 AVAILABLE / DISABLED / MISSING_DEPENDENCY / INCOMPATIBLE，不触发类初始化。配置优先级为 `dlz.lens.capture.<key>` > 组名 `dlz.lens.capture.<group>` > auto；组级 false 优先于显式子项。
- `CaptureIntegrationRegistry`（每个应用上下文一份，实现协议 `PluginStatusReporter`）维护各适配器真实状态：探测可用记为 NO_INSTANCE（可用 ≠ 已安装），实际安装才转 ENABLED，失败 DEGRADED；`redis` 组降级级联到其子适配器；告警按 key 去重；`snapshot()` 随传输层批次上报给 Admin。
- `GuardedCapturePostProcessor` 包装每个采集 BeanPostProcessor：构造失败或处理异常只登记降级并返回原始 Bean，绝不重试业务调用；对原地修改的 RestTemplate 通过反射检查真实拦截器再判定 installed。

### 3. Web 请求故事生命周期

- `WebTraceFilter`（注册于 `/*`，最高优先级附近，名称 `dlzWebTraceFilter`）：
  1. 规范化路径，跳过 Console 路径、静态资源（html/css/js/ico/png）与 `/actuator`；
  2. 入站 `X-Trace-Id` 校验格式（`[A-Za-z0-9_-]{8,64}`）、合法则复用为分布式 traceId，否则生成新值；每个请求始终创建新的局部 storyInstanceId；
  3. 绑定 `RuntimeTraceContext` 与 MDC，写入请求属性与响应头 `X-Trace-Id` / `X-DLZ-Story-Id`；
  4. 捕获 IO/Servlet/Runtime/Error 作为失败；finally 中若异常且状态码 <400 按 500 上报，调用 `collector.completeTrace` 提交完成事实并清理线程上下文。
- `StoryEntryInterceptor` 在 Handler 执行前补充路由模板 `BEST_MATCHING_PATTERN_ATTRIBUTE` 与 HandlerMethod 类/方法名，无需业务注解。
- `BusinessResultAdvice`（ResponseBodyAdvice）只读取响应信封的 success/code/message 字段判断业务失败并写入上下文，不缓冲/重写响应体；Map 或 Bean 访问异常被吞掉。需配置 `dlz.lens.business-success-code` 才启用。
- 仅需日志 traceId 时，没有采集运行时的应用会命中 `MdcWebTraceAutoConfiguration`，注册轻量的 `MdcWebTraceFilter`（只绑定上下文与 MDC，不产生事件）。

### 4. 异步与线程池传播

- `TraceTaskExecutionAutoConfiguration` 在 Boot 默认任务执行配置之前注册 `TraceTaskDecorator` 与 `TaskExecutorCustomizer`，把上下文快照传播到 Boot 默认线程池；`TraceTaskDecorator` 委托 `RuntimeTraceContext.wrap`，执行完恢复原线程上下文并释放异步分支计数。
- 自行创建且不经过 `TaskExecutorBuilder` 的线程池需显式设置该 decorator。异步分支的完成依赖快照 `complete()`，否则故事会等待到超时并标记缺失。

### 5. 后台任务与业务方法 AOP

- `BackgroundTaskAdvisor`（`dlz.lens.tasks.enabled=true`）：识别 `@Scheduled/@Schedules`（SCHEDULED）、Kafka/Rabbit 监听（MESSAGE）、`@EventListener`（EVENT），只匹配 public、非 static/final、返回 void 且非 `@Async` 的方法；通过 `LensTasks.call` 创建独立故事并在结束时提交完成事实；记录发现的任务（上限 2000）供路由登记。
- `BusinessMethodAdvisor`（`dlz.lens.method.enabled=true`，规则 `dlz.lens.method.includes`）：精确类名白名单（拒绝 Lens/Spring 包），仅方法名支持 `*`；排除异步/Future/Reactive 返回类型及 `@Async`；记录 `BUSINESS_METHOD` 并设置/恢复 `methodEventId`。执行顺序低于任务顾问，保证定时方法先建立故事。

### 6. 路由登记

`MappingRegistration` 在 `ApplicationReadyEvent` 后（`dlz.lens.catalog.register=true`）由守护线程执行：反射读取 `requestMappingHandlerMapping` 的路由/方法/handler（不实例化 Controller），合并 BackgroundTaskAdvisor 发现的后台任务，按 50 条分批 POST 到 Admin `/entries`（独立 Bearer Token、2s/5s 超时），整个过程受采集抑制保护；失败只告警。

### 7. 各插件自动配置

- JDBC：`DataSourceBeanPostProcessor` 通过 `ProxyDataSource.wrap` 幂等包装容器中的所有 DataSource（仅采集运行时已启动时）。
- MyBatis：`LensClientAutoConfiguration.MyBatisConfiguration` 为每个 SqlSessionFactory 幂等注册 `MyBatisSqlInterceptor`；`LensMyBatisAutoConfiguration` 仅在不存在故事采集运行时且显式开启 `dlz.lens.mybatis.standalone-log-enabled` 时注册独立 SQL 日志拦截器。
- HTTP：`HttpAutoConfiguration` 分别包装 RestTemplate、OkHttp、Feign，并为 WebClient 注册 `WebClientCustomizer` 追加 `LensExchangeFilterFunction`（幂等）。
- Redis：Spring Data Redis 与 Lettuce 各自注册连接后置处理器，均经过 `GuardedCapturePostProcessor`。
- Logback：满足探测且存在 CaptureService 时，`LensLogbackLifecycle` 在初始化时向 ROOT logger 挂载 `LensLogbackAppender`，销毁时摘除并停止。

## 配置速览

| 前缀/属性 | 作用 |
| --- | --- |
| `dlz.lens.enabled` | 总开关（配置有效 server-url 时默认 true） |
| `dlz.lens.server-url` / `dlz.lens.token` | Admin 基础地址与 Agent 上报令牌；缺失时客户端采集禁用但业务照常启动 |
| `dlz.lens.app-name` / `build-version` / `instance-id` | 身份与构建信息 |
| `dlz.lens.capture.<group>` / `capture.<key>` | 适配器开关：auto / true / false |
| `dlz.lens.performance-enabled` / `spool-*` / `transport-*` | 传输与性能模式配置 |
| `dlz.lens.capture-*` / `stack-strategy` / `sample-rate` | 数据策略与采样 |
| `dlz.lens.tasks.enabled` / `method.enabled` / `method.includes` | 后台任务与业务方法观测 |
| `dlz.lens.business-success-code` | 响应信封成功码（启用业务失败识别） |
| `dlz.lens.catalog.register` | 是否登记路由到 Admin 业务目录 |
| `dlz.lens.log.min-level` | Logback 故事日志最低级别（默认 WARN） |

完整说明见[配置参考](../docs/06-参考手册/配置参考.md)。

## 测试

```bash
mvn -pl dlz-lens-spring-boot-starter -am test
```

测试覆盖：上下文与配置隔离（`DlzLensStarterContextTest`、`CaptureIsolationTest`）、能力条件与状态（`CaptureConditionsTest`）、客户端自动配置与环境后处理（`LensClientAutoConfigurationTest`、`LensEnvironmentPostProcessorTest`）、Web/任务/线程池/业务结果/入口拦截（`WebTraceFilterTest`、`MdcWebTraceFilterTest`、`StoryEntryInterceptorTest`、`TraceTaskDecoratorTest`、`BusinessResultAdviceTest`、`TaskCaptureTest`、`BusinessMethodTest`）、路由登记与独立 MyBatis 日志等。
