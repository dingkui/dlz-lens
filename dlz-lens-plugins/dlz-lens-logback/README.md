# dlz-lens-logback

将活动请求中的 WARN / ERROR 日志模板关联到运行故事。完整构建、配置和运行说明见[完整文档](../../docs/04-应用接入/Logback故事关联.md)。

## 设计要点

1. **只采集不可变模板**：只取 `ILoggingEvent.getMessage()`（日志模板），刻意不采集格式化后的参数与 MDC，避免业务敏感值和动态内容进入事件存储。
2. **只在故事内采集**：要求当前线程存在活动追踪上下文（`CaptureContexts.current() != null`）且未被抑制；后台任务或无请求线程的日志不产生事件。
3. **避免自采集循环**：过滤 `com.dlz.lens.*` 与 `ch.qos.logback.*` 的 logger，防止采集/日志组件自身输出触发新事件。
4. **不干扰业务日志**：以普通 `AppenderBase` 扩展点实现，只旁路提交事件，不替换或修改业务日志输出。
5. **来源可解释**：利用采集记录中已解析的调用方位置生成 `LOGGING_EVENT` 来源、`BUSINESS_ORIGIN` 角色、置信度 0.85 的源码锚点。
6. **采集异常隔离**：任何异常都捕获并上报 `captureFailed("logback")`，不影响 Logback 自身输出链。

## 实现方法

- `LensLogbackAppender extends AppenderBase<ILoggingEvent>`，构造时接收 `CaptureService` 与最低级别（默认 `Level.WARN`），并设置名称为 `DLZ_LENS_STORY`。
- `append(event)` 的过滤顺序：
  1. 事件为 null 或级别低于阈值 → 忽略；
  2. 无活动追踪上下文或处于采集抑制状态 → 忽略；
  3. logger 名以 `com.dlz.lens.` 或 `ch.qos.logback.` 开头 → 忽略；
  4. 通过后调用 `collector.newRecord(ExecuteType.LOG, 模板, 0)` 创建记录，`operationType` 设为日志级别字符串（WARN/ERROR），`costMs=0`，通过 `collector.collect(record)` 提交。
- `loggingAnchor(record)`：若记录已解析出 `CallerInfo`，则构造 `SourceAnchor`（role=`BUSINESS_ORIGIN`、provenance=`LOGGING_EVENT`、confidence=0.85，reason 说明“故事上下文活动期间的同步 Logback 调用点”）；无调用方时返回空锚点集合。
- 与故事链路的关联：事件类型为 `ExecuteType.LOG`，由 client 运行时补齐当前 `traceId / storyInstanceId / segmentId / laneId`；Admin 据此把日志模板归档到对应故事中。

### 如何接入

由 Starter 以 Logback Appender 形式挂载（或按文档在 `logback-spring.xml` 中配置）；应用只需引入依赖并开启采集，无需修改业务日志代码。