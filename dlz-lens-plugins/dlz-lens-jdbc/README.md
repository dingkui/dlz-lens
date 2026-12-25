# dlz-lens-jdbc

JDBC SQL、调用来源与事务事实采集插件。完整构建、配置和运行说明见[完整文档](../../docs/04-应用接入/JDBC集成.md)。

## 设计要点

1. **通用拦截，不绑定连接池**：只依赖 JDBC 接口，通过 JDK 动态代理包装 DataSource → Connection → Statement，对 Hikari、Druid、Tomcat JDBC 等连接池无侵入。
2. **SQL 只采一次**：真实 SQL 执行由本插件记录；MyBatis 等上层框架插件只通过 `SemanticContext` 补充 `MapperLocation`，不重复产生事件。
3. **以真实执行时刻为准**：参数在 `setXxx` 时收集、执行时快照；SQL 执行耗时用单调时钟测量，异常原样抛出。
4. **默认保护参数隐私**：未开启参数采集时只保留 `MaskedValue`（类型名）；流、Blob、Clob、Array 等大对象一律只记录占位字符串。
5. **事务边界独立建模**：`setAutoCommit(false)`、`commit`、`rollback`、保存点回滚分别产生 `ExecuteType.TX` 事件，并以 `transactionId` 关联同事务内的 SQL 事件。
6. **采集失败不影响业务**：包装或记录任一环节异常都只上报 `captureFailed("jdbc")`，并回退为原始对象或原始结果。

## 实现方法

### 代理链

```mermaid
flowchart LR
    DS[ProxyDataSource] -->|getConnection| C[TracingConnection]
    C -->|prepareStatement| PS[TracingStatement]
    C -->|createStatement| SH[TracingStatementHandler]
    C -->|setAutoCommit / commit / rollback| TX[事务事件 TX]
    PS -->|setXxx 记录参数<br/>execute* 记录 SQL| E[CaptureRecord]
    SH -->|execute* 带 SQL 参数| E
```

- `ProxyDataSource`：实现 `InvocationHandler`，只拦截 `getConnection`，其余委托；`wrap` 幂等并保留 `unwrap/isWrapperFor` 语义；包装异常上报后返回原始 Connection。
- `TracingConnection`：拦截 `prepareStatement(String,...)`（返回 `TracingStatement`）、`createStatement()`（返回内部 `TracingStatementHandler` 动态代理）和事务方法；事务 ID 由 `TraceContext.startTransaction` 生成并存入上下文。
- `TracingStatement`：直接实现 `PreparedStatement` 的委托类，覆盖 `execute`、`executeQuery`、`executeUpdate`、`executeLargeUpdate`、`executeBatch` 及 Statement 的带 SQL 重载；其余方法直接转发。
- `TracingStatementHandler`：普通 `Statement` 的代理处理器，只拦截首参为 SQL 字符串的 `execute*` 方法。

### 关键实现细节

- **参数快照**：参数按 JDBC 下标存入 `TreeMap`，执行时通过 `snapshotParams()` 展开为从 0 开始的 `Object[]`，写入 `CaptureRecord.paramArray`；`clearParameters` 同步清空本地快照。
- **参数脱敏**：`setParam` 依据 `collector.captureParameters()` 决定存真实值还是 `MaskedValue.of(value)`；调用方显式传入 `MaskedValue` 时始终保留占位。
- **Mapper 关联**：`TracingStatement` 构造时快照当前 `SemanticContext.getMapperLocation()`，执行记录时优先取上下文中的最新值，保证 MyBatis 拦截器设置的 Mapper 位置能关联到对应 SQL。
- **批量语句**：`addBatch()` 保存当前参数快照，`executeBatch()` / `executeLargeBatch()` 在 SQL 后附加批次标记记录一次事件，并在 `finally` 清空批次缓存。
- **事务事件**：`markTxStart` 仅在上下文存在且未处于事务中时创建 `tx-...` 事务 ID 并记录 BEGIN；`markTxEnd` 记录 COMMIT/ROLLBACK 并在成功后调用 `endTransaction`；异常时记录失败事件但保留原异常。
- **语句类型识别**：按 SQL 前缀映射 `ExecuteType`（SELECT/WITH/SHOW/DESCRIBE → SELECT，INSERT/UPDATE/DELETE 对应映射，其余 OTHER_SQL），仅用于分类展示。
- **栈深度**：创建记录时传入 skipDepth 3/4，使 Caller 解析跳过代理层与采集自身栈帧。

### 如何接入

在 Starter 或业务配置中通过 `ProxyDataSource.wrap(dataSource, captureService)` 包装数据源（Boot Starter 会自动完成），无需修改业务代码或 SQL。