# dlz-lens-plugins

Lens 运行时采集插件的 Maven 聚合器。各插件只依赖 `dlz-lens-protocol` 的采集契约，把框架调用转换为路径统一的事实事件，由 Client 运行时负责采样、脱敏、队列与上报。

## 子模块

| 模块 | 采集内容 | 包装方式 |
|---|---|---|
| [`dlz-lens-jdbc`](dlz-lens-jdbc/README.md) | SQL、参数、批处理、事务边界 | DataSource / Connection / Statement 动态代理 |
| [`dlz-lens-mybatis`](dlz-lens-mybatis/README.md) | Mapper 接口、方法与 XML/注解/Provider 来源 | MyBatis `Interceptor` + `SemanticContext` |
| [`dlz-lens-http`](dlz-lens-http/README.md) | RestTemplate、OkHttp、WebClient、Feign 出站调用 | 拦截器 / Filter / Client 包装 + BeanPostProcessor |
| [`dlz-lens-redis`](dlz-lens-redis/README.md) | Spring Data Redis / Lettuce 同步与异步命令 | Connection 代理与命令证据工具 |
| [`dlz-lens-logback`](dlz-lens-logback/README.md) | 故事内 WARN/ERROR 日志模板 | Logback Appender |

Spring 与 Servlet 桥接位于两个 Starter，共用 client 运行时；本聚合器不包含 Starter 代码。

## 设计思路

### 1. 只依赖协议，不依赖运行时

所有插件的生产依赖和测试都只能指向 `dlz-lens-protocol`（聚合 POM 用 maven-enforcer 的 bannedDependencies 强制约束），不能导入 client 实现、Admin、传输或存储。插件通过构造注入的 `CaptureService`、`ObjectProvider<CaptureService>` 与静态入口 `CaptureContexts` / `SemanticContext` 工作，因此：

- 插件不知道事件如何排队、上报、落库，也不构造 `EventBatch`；
- 插件测试只需提供轻量的契约替身即可运行；
- 宿主框架依赖全部为 provided / optional，由业务应用自带，不强制升级或引入额外依赖。

### 2. 采集是旁路，失败不改变业务

这是所有插件共同遵守的第一原则，具体落到四处：

1. **未启用快路径**：collector 为 null、`!isStarted()` 或 `CaptureContexts.isSuppressed()` 时直接执行原始调用，不做对象分配、不读元数据；
2. **包装失败回退原对象**：代理/拦截器创建失败时返回原始 Connection、Statement、Client、DataSource，并调用 `captureFailed(adapter)` 上报降级；
3. **记录失败只降级**：所有 `newRecord / finish / collect / captureFailed` 调用都包在 `try/catch(Throwable)` 中，捕获后只上报 `captureFailed`，绝不向业务线程抛出；
4. **原始语义保留**：业务返回值、业务异常（包括反射产生的 `InvocationTargetException` 解包后的 cause）、响应流与连接生命周期都不被改写；异步 API 只在完成/失败/取消回调中结束采集。

### 3. 包装策略按框架特性选择

| 场景 | 策略 | 原因 |
|---|---|---|
| JDBC | JDK 动态代理（DataSource → Connection → Statement） | 不依赖连接池实现，不修改驱动类，对普通 `Statement` 与 `PreparedStatement` 都能覆盖 |
| Redis Spring Data | JDK 动态代理 + 递归包装 `*Commands` 接口 | 业务常通过子接口调用，需要同时实现所有 public 接口才能兼容强转 |
| Redis ConnectionFactory | Spring `ProxyFactory`（可子类化时用 CGLIB） | 保持按具体实现类注入的兼容性 |
| OkHttp / WebClient / Feign | 拦截器 / `ExchangeFilterFunction` / `Client` 装饰器 | 框架原生扩展点，最贴近真实请求与响应 |
| RestTemplate / OkHttp / Feign / Redis Bean | `BeanPostProcessor` 自动装配 | 业务无需改代码；用 `ObjectProvider` 懒解析 collector 避免 Bean 顺序耦合 |
| MyBatis | 原生 `Interceptor` 插件机制 | 只读取 `MappedStatement` 元数据，不改变执行链 |
| Logback | 自定义 `Appender` | 不替换业务日志输出，只旁路采集 |

自动化包装都做了幂等判断（检查已有拦截器类型、`isWrapped`、既存代理对象），重复处理不会产生重复采集。

### 4. 一次操作一条事实，不重复计数

- JDBC 才是 SQL 事实的唯一记录点；MyBatis 插件通过 `SemanticContext` 传递 `MapperLocation`，明确不重复记录 SQL。
- HTTP 各适配器统一调用 `HttpCaptureMetadata` 写入 `HttpDetails`，字段结构与脱敏白名单一致。
- Redis 各适配器统一调用 `RedisCommandEvidence` 生成命令名与 key 指纹。
- 事务边界（BEGIN/COMMIT/ROLLBACK）由 JDBC Connection 代理以 `ExecuteType.TX` 单独记录，SQL 事件通过 `transactionId` 关联。

### 5. 数据最小化与隐私边界

- HTTP 只记录头部白名单（`content-type`、`content-length`、`accept`），绝不读取请求/响应体，也不采集 Authorization / Cookie；URL 截断到 2000 字符；
- JDBC 默认只记录 `MaskedValue`（类型名），开启 `captureParameters` 才保留真实参数；流、Blob、Clob 等只记录占位字符串；
- Redis 永不存储原始 key、value、参数与返回体，只存单个 key 的加盐 HMAC-SHA256 指纹；
- 日志只采集不可变的日志模板，不采集格式化参数与 MDC。

### 6. 上下文与来源证据

- 跨应用链路：HTTP 插件把当前 traceId 写入 `X-Trace-Id` 请求头，下游读取后复用同一 Trace；
- 进程内语义：MyBatis 拦截器压入 `SemanticContext` 作用域并设置 `MapperLocation`，JDBC 的 `TracingStatement` 在执行时读取并写入事件；
- 异步传播：WebClient、Lettuce 异步命令等返回 `CompletionStage` / `Mono` 的适配器，在调用前捕获 `ContextSnapshot`，完成回调中释放（`complete()`），并使用原子状态保证只结束一次；
- 来源锚点：Feign 通过反射读取 MethodMetadata 生成 `FRAMEWORK_OWNER` 锚点（置信度 0.98），Logback 生成 `LOGGING_EVENT` 锚点（置信度 0.85）；缺信息时保持未知，不猜测。

## 用法

该模块是 `pom` 聚合器，不能作为运行时依赖。业务应用优先使用 Boot Starter；只有在定制组合时才单独选择插件。每个插件的设计要点与实现方法见各自 README，完整配置与运行说明见对应接入文档：

- [JDBC 集成](../docs/04-应用接入/JDBC集成.md)
- [MyBatis 集成](../docs/04-应用接入/MyBatis集成.md)
- [HTTP 客户端集成](../docs/04-应用接入/HTTP客户端集成.md)
- [Logback 故事关联](../docs/04-应用接入/Logback故事关联.md)
- [采集控制与 Redis](../docs/06-参考手册/采集控制与Redis.md)

新增插件请阅读[插件开发指南](../docs/07-开发指南/插件开发指南.md)。

## 验证

```bash
mvn -q -pl dlz-lens-plugins/dlz-lens-http,dlz-lens-plugins/dlz-lens-jdbc,dlz-lens-plugins/dlz-lens-mybatis,dlz-lens-plugins/dlz-lens-redis,dlz-lens-plugins/dlz-lens-logback -am test
```

插件单元/契约测试只能依赖协议；真实 Client 与插件联调位于 `test/integration-tests`。