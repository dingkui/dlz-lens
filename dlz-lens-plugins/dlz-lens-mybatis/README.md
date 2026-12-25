# dlz-lens-mybatis

Mapper、XML、注解和 Provider 来源增强插件。完整构建、配置和运行说明见[完整文档](../../docs/04-应用接入/MyBatis集成.md)。

## 设计要点

1. **只增强来源，不重复采 SQL**：SQL 事实由 `dlz-lens-jdbc` 在 JDBC 执行层记录；本插件通过 MyBatis `Interceptor` 读取 `MappedStatement` 元数据，解析出 `MapperLocation` 并放入 `SemanticContext`，JDBC 插件记录 SQL 时读取并附加，保证一次执行只有一条事件。
2. **定义来源多形态覆盖**：同时解析 Mapper 接口类/方法/描述符、Java 源码行号；XML 资源路径与 statement 行号；注解方式；Provider 方式的 Provider 类与方法。
3. **静态证据只解析一次**：解析结果按 `statementId|resource` 缓存（`ConcurrentHashMap`，上限 10000 条），达到上限后退化为按次解析，避免内存无限增长。
4. **作用域隔离**：每次拦截 `push` 一个 `SemanticContext` 作用域并在 `finally` 关闭，保证嵌套调用与异常路径都不泄漏 Mapper 位置。
5. **失败只降级**：解析或采集侧异常只记 debug 日志并触发降级回调，不影响 MyBatis 执行。
6. **可选独立 SQL 日志器**：`LensMyBatisSqlLogInterceptor` 独立于故事采集，供只需要 SQL DEBUG 日志的场景使用。

## 实现方法

### 来源增强拦截器（`MyBatisSqlInterceptor`）

拦截 `Executor` 的 `query` 两种签名与 `update`：

```mermaid
flowchart LR
    EX[Executor.query/update] --> MS[MappedStatement]
    MS --> R[resolveMapperLocation]
    R --> C1[statementId 拆接口与方法]
    R --> C2[反射方法描述符 + Java 行号]
    R --> C3[XML 资源规范化 + statement 行号]
    R --> C4[Provider 元数据]
    R --> ST[(statementIndex 缓存)]
    C1 --> SC[SemanticContext.push + setMapperLocation]
    SC --> JDBC[JDBC 执行时读取]
```

- **接口解析**：`statementId` 形如 `com.example.OrderMapper.selectById`，按最后一个点拆分类名和方法名；反射加载类（`Class.forName(..., false, contextClassLoader)`），取源文件名（内部类取外层类名）、同名方法（唯一匹配时）生成 JVM 描述符 `jvmDescriptor`；通过 `CaptureContexts.resolveSource` 获取源码路径后，用 `findJavaMethodLine` 定位方法行号（跳过 `//` 注释行）。
- **XML 定位**：`findXmlStatementLine` 按 `<select|insert|update|delete|sql ... id="xxx">` 正则逐行扫描资源，支持 Spring 的 `[...]` 资源描述、`file:`、文件系统路径与 classpath 资源；`normalizeResourceIdentity` 将资源规范化为 classpath 相对路径。
- **Provider 解析**：识别 `ProviderSqlSource`，通过 `MetaObject` 读取 `providerType` / `providerMethod`，失败时保留 `definitionKind=PROVIDER`。
- **降级回调**：构造时可传入 `Runnable degraded`，解析失败或采集异常时触发，用于运行时统计降级状态。

### 独立 SQL 日志拦截器（`LensMyBatisSqlLogInterceptor`）

- 拦截 `StatementHandler` 的 `query` / `queryCursor` / `update`，在调用执行后以 DEBUG 输出 `traceId=... (Caller.java:42) Mapper.method 耗时ms sql=...`。
- **配置**（`LensMyBatisSqlLogProperties` / Spring Boot 前缀 `dlz.lens.mybatis`）：`enabled` 开关、`showCaller`、`showMapper`、`loggerName`（默认 `dlz-sql`）、`sqlDisplayMode`（`EXECUTABLE` 默认或 `TEMPLATE`，未知值回退 EXECUTABLE）。
- **SQL 渲染**：`EXECUTABLE` 模式按 ParameterMapping 提取参数并用 `SqlParameterBinder` 回填；`TEMPLATE` 模式保留 `?` 并在末尾追加 `params=[...]`。`SqlParameterBinder` 单次扫描并跟踪单引号字符串状态，仅在字符串外替换占位符，字符串单引号转义为两个单引号。
- **调用位置**：扫描堆栈过滤 MyBatis、Spring、JDK、jakarta/javax 与 Lens 自身帧，输出业务调用文件与行号。
- **日志声明**：日志输出目标是可配置的 logger 名（`dlz-sql`），需要按配置动态获取 Logger，因此该类保留 `LoggerFactory.getLogger(properties.getLoggerName())`，其余固定类名 logger 均使用 Lombok `@Slf4j`。

### 测试

- `LensMyBatisSqlLogPropertiesTest`：SQL 展示模式默认值与归一化规则。
- `MyBatisStatementLocatorTest`：classpath XML 中 statement 行号精确定位，缺失返回 0。

### 如何接入

将 `MyBatisSqlInterceptor` 注册为 MyBatis 插件（Starter 自动装配）；需要独立 SQL 日志时再额外注册 `LensMyBatisSqlLogInterceptor`。注意 Spring Cloud / 代理场景下需确保拦截器注册在真实 Executor 链上。