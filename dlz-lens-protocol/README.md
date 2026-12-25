# dlz-lens-protocol

Lens 的协议与采集契约模块：只定义**事实数据模型**和**框架无关的采集接口**，不包含运行时、ThreadLocal 实现、网络传输、持久化或分析逻辑。

- 线上事实模型（`model`）被 Client、插件、Starter 与 Admin 共同使用；
- 采集契约（`plugin`）只供插件与运行时（Client / Starter）使用；
- 批次信封与确认（`transport`）只描述 Agent 与 Server 之间的数据形态。

相关文档：[架构与开发](../docs/07-开发指南/架构与开发.md)、[通信协议](../docs/06-参考手册/通信协议.md)、[插件开发指南](../docs/07-开发指南/插件开发指南.md)。

## 设计目标

1. **单一事实来源**：SQL、HTTP、Redis、事务、日志等运行时事件共用 `EventRecord`，避免各插件各自造模型、各端各自解析。
2. **零框架依赖**：模块为 Java 8 基线，编译期仅依赖 `jackson-annotations`。不引入 Spring、MyBatis、Servlet 等任何宿主框架，保证 Boot 2 / Boot 3、插件、Admin（Java 17）可以独立演进。
3. **依赖方向单向**：Client、插件、Starter、Admin 依赖 Protocol；Protocol 不反向依赖任何模块内部的运行时实现。

```mermaid
flowchart LR
    P[dlz-lens-protocol]
    C[dlz-lens-client 采集与上报] --> P
    I[JDBC / MyBatis / HTTP / Redis / Logback 插件] --> P
    S[Boot 2 / Boot 3 Starter] --> C
    S --> I
    D[Admin 接收与分析] --> P
```

## 包结构与分层思路

| 包 | 定位 | 关键类型 |
| --- | --- | --- |
| `com.dlz.lens.protocol.model` | **线上事实模型**：可序列化、可跨网络传输的业务事实 DTO | `EventRecord`、`ExecuteType`、`TriggerType`、`CallerInfo`、`MapperLocation`、`StackFrame`、`SqlParameter`、`HttpDetails`、`ExceptionDetail`、`SourceAnchor` / `SourceAnchorRole` / `SourceAnchorProvenance` / `SourceAnchorSet`、`BuildIdentity` |
| `com.dlz.lens.protocol.transport` | **传输形态**：批次信封、完成事实与确认回执 | `EventBatch`、`TraceCompletion`、`EventAcknowledgement` |
| `com.dlz.lens.protocol.plugin` | **进程内采集契约**：插件看到的全部 SPI 与内部记录模型 | `CaptureService`、`CaptureScope`、`CaptureRecord`、`NoopCaptureService`、`CaptureContexts`、`ContextAccess`、`TraceContext`、`ContextSnapshot`、`ContextScope`、`SemanticContext`、`PluginDescriptor`、`CapabilityResult`、`PluginStatusReporter`、`MaskedValue` |

三层分开的原因：

- `model` 是“事实长什么样”，既要能被采集侧写，也要能被服务端读，因此字段命名与序列化约定就是协议本身；
- `transport` 只回答“怎么打包、怎么确认”，把批次身份（bootId / batchSequence）、重试幂等语义与业务事实解耦；
- `plugin` 只回答“进程内怎么采、怎么传播上下文”，**插件只能依赖这个包**，不得导入 Client 实现、Admin、传输或数据库；插件自身测试用契约替身即可运行，不需要拉起真实运行时。

## 核心设计思路

### 1. 事实与派生分离

`EventRecord` 只承载**原始事实**：执行类型、SQL/命令、耗时、结果、异常、调用位置、链路标识。

慢查询判定（`exceedsSlowThreshold` 等阈值策略）、N+1、格式化 SQL、故事（Story）编译、比较验收都属于 **Admin 的派生视图**，不放回协议。这样客户端保持轻量，规则变化无需升级业务侧依赖，历史原始事实也能按新规则重新分析。

### 2. 进程内数据与线上数据分离

`CaptureRecord` 继承 `EventRecord`，但额外字段全部为 `transient + @JsonIgnore`：

- `paramArray`：PreparedStatement 原始参数数组；
- `rawStackTrace`、`stackSkipDepth`：采集期原始堆栈与跳帧深度；
- `priority`、`captureStackStrategy`、`captureSamplingDecision`：采样与优先级内部状态。

采集期需要大对象、敏感对象来推断调用方与还原参数，但这些内容**绝不能随 JSON 出进程**。把它们隔离在 `CaptureRecord` 的 transient 字段中，既不污染 wire 模型，也避免误传。

采集完成后可调用 `clearParamArray()` 尽早释放参数引用。

### 3. 链路标识分层

一条事件可能同时处于“分布式调用”“本地请求”“异步分支”“事务”四种上下文里，因此用不同字段表达不同维度：

| 字段 | 语义 | 为什么不能合并 |
| --- | --- | --- |
| `traceId` | 分布式关联标识，可跨服务透传 | 同一 Trace 可包含多个请求，不能当成本地实例主键 |
| `storyInstanceId` | 一次入站请求在当前进程中的唯一故事实例 ID | 客户端重试或复用同一 Trace ID 时仍应生成不同实例 |
| `segmentId` | 当前应用/进程片段 ID | 跨应用时同一故事由多个片段组成 |
| `laneId` | 同一故事中的执行 lane，异步任务拥有独立 lane | 串行因果链无法直接表达并发分支 |
| `parentEventId` | 因果父事件 ID，空表示 lane 根节点 | 表达事件之间的因果先后 |
| `methodEventId` | 最近一层包裹的方法事件 ID | 与方法入口事件关联，独立于 lane 上前一个事件 |
| `transactionId` / `inTransaction` | 事务 ID 与是否在事务中 | `setTransactionId` 同步维护 `inTransaction`，二者始终一致 |
| `seqInTrace` | trace 内序号 | 用于排序与完整性校验 |

耗时统一使用发起进程内的单调时钟（`costMs` / `totalCostMs`），不跨机器相减计算耗时。

### 4. 来源证据模型（SourceAnchor）

单一堆栈帧经常指向框架内部或动态代理，无法代表真正的业务来源。`SourceAnchor` 因此把“位置”拆成四类信息：

- **语义角色** `SourceAnchorRole`：`BUSINESS_ORIGIN`（业务起点）、`DIRECT_CALLER`（直接调用方）、`FRAMEWORK_OWNER`（框架归属，如 Mapper 方法）、`DEFINITION_SITE`（接口/定义位置）、`EXECUTION_SITE`（实际执行位置，如 XML statement）；
- **证据来源** `SourceAnchorProvenance`：堆栈、请求处理器、MyBatis 元数据、Feign 元数据、日志事件、资源索引、启发式推测，来源越直接置信度越高；
- **置信度与选择原因**：`confidence` + `selectionReason`，解释为什么选中该锚点；
- **稳定标识**：`lineNumber` 只作导航提示，**不参与身份计算**；`stableKey()` 由 `role:owner:methodName:descriptor` 组成（owner 依次取 `className`、`repoRelativePath`、`fileName`），用于去重和跨代码版本比对。

`SourceAnchorSet` 按 `stableKey()` 去重，并支持 `best(role)` 按角色取置信度最高者。所有公开方法加锁，因为采集线程写入与消费线程读取可能并发。缺信息时保持未知，不做猜测。

### 5. 采集契约：失败隔离

采集是旁路能力，**任何采集故障都不能改变业务返回值或原始异常**：

- `CaptureService.begin(type, target)`：服务未启动时返回 `CaptureScope.noop()`；内部捕获所有 `Throwable`，采集初始化失败只退化为空作用域；
- `CaptureScope`：记录开始时间（`System.nanoTime`）与可选的业务异常，`close()` 用 `AtomicBoolean` 保证 `finish` **最多调用一次**；若 `finish` 抛异常，异常被吞掉并尝试上报 `captureFailed("plugin")`，降级调用自身的异常同样忽略；
- `NoopCaptureService`：采集关闭时的空实现，不创建记录对象、不启动线程、不联网，把所有方法压到最小开销；
- 同步 API 可直接使用 try-with-resources；异步 / reactive API 必须在真实完成、失败或取消回调中结束，不能在返回 Future / Publisher 时提前 close。

### 6. 上下文传播：协议只留接口

具体 ThreadLocal 实现与 Servlet / Spring / 异步桥接由 Client 和 Starter 提供，协议模块只定义访问入口与快照契约：

- `CaptureContexts` 是静态注册点（`volatile ContextAccess`），运行时通过 `install` 注入实现；未安装时所有访问安全返回 null / NOOP / false；
- `CaptureContexts.capture()` 在提交异步任务前拍下 `ContextSnapshot`，目标线程通过 `activate(snapshot)` 获得 `ContextScope`，关闭时恢复激活前的上下文；提交失败或取消未执行时调用 `complete()` 释放活跃分支计数；同一快照不应长期缓存复用；
- `SemanticContext` 是独立于追踪上下文的“业务语义”栈式键值存储（如当前 Mapper 位置），推荐使用 `try (SemanticContext.Scope ignored = SemanticContext.push()) { ... }` 配对压栈/弹栈；采集未启用时为无操作。

这种显式传播比隐式继承更可控：跨线程边界必须由调用方明确决定带不带上下文。

### 7. 插件 SPI

- `PluginDescriptor`：插件 ID 必须匹配 `[a-z][a-z0-9.-]{0,63}`，构造时即校验；事件类型集合做防御性拷贝并不可变；
- `CapabilityResult`：区分 `AVAILABLE`、`DISABLED`、`MISSING_DEPENDENCY`、`INCOMPATIBLE` 并附原因；**AVAILABLE 只表示前置条件满足，不代表已安装**；
- `PluginStatusReporter`：目标实例真实安装成功后才上报 `installed`，安装或采集失败上报 `degraded`。运行时据此区分“依赖具备”与“实际生效”，避免只注册 BeanPostProcessor 就误判为已采集；
- `MaskedValue`：需要保留参数结构但禁止落盘真实值时，用 `ofType(...)` / `of(...)` 生成只含类型名的占位对象。

### 8. 序列化与数据边界

协议层直接固化兼容性、体积上限与隐私边界，而不是依赖各端自觉：

- **版本**：`EventBatch.SCHEMA_VERSION = 2`，独立于产品版本，未发布原型不提供旧协议兼容；
- **向前兼容**：`EventRecord` 标注 `@JsonIgnoreProperties(ignoreUnknown = true)`；但未知枚举值必须反序列化报错，不做猜测；
- **体积**：可选字段用 `@JsonInclude(NON_NULL)`（如 `methodEventId`、`triggerType`）；列表 setter 对 null 兜底为空集合；
- **异常有界**：`CaptureRecord.markFailed` 递归展开 cause 与 suppressed，最多 8 个节点、每异常最多 40 帧堆栈、消息最多 1000 字符；超限置 `exceptionTruncated` / `ExceptionDetail.truncated`，并用 `IdentityHashMap` 防止异常环死循环；
- **隐私**：HTTP 只记录元数据（`HttpDetails` 不读不存请求/响应体）；Redis 只存加盐单向指纹 `redisKeyFingerprint`，不存原始 key/value；`CaptureRecord` 内部字段不序列化；
- **未知值语义**：`affectedRows`、`costMs`、正文大小等未知值用 `-1`，不能解释为零；可选对象缺省为 `null`；`droppedEventCount` 负值自动归零。

## 典型用法

### 插件侧：一次同步采集

```java
// capture 为注入的 CaptureService；delegate 为原始业务调用。
try (CaptureScope scope = capture.begin(ExecuteType.HTTP, "GET inventory")) {
    try {
        return delegate.call();
    } catch (Exception businessFailure) {
        scope.failed(businessFailure);
        throw businessFailure;
    }
}
```

业务调用只执行一次，返回值和异常对象原样保留。需要在 `CaptureRecord` 上补充框架字段时使用 `scope.getRecord()`（可能为 null），所有采集读写放在独立保护块中，失败只调用 `captureFailed`。

### 异步：显式传递上下文

```java
ContextSnapshot snapshot = CaptureContexts.capture();
executor.execute(() -> {
    try (ContextScope ignored = CaptureContexts.activate(snapshot)) {
        // 异步分支内产生的事件自动继承 traceId / storyInstanceId / laneId
    } finally {
        // 分支完成（成功/失败/取消）后释放活跃分支计数
        snapshot.complete();
    }
});
// 若提交失败或任务被取消且未执行，也要调用 snapshot.complete()
```

### 新增采集能力的接入路径

1. 运行时（Client / Starter）实现 `ContextAccess`（线程上下文、快照、语义上下文、源码解析）并调用 `CaptureContexts.install(...)` 注册；
2. 运行时提供 `CaptureService` 实现（创建 `CaptureRecord`、入队、完成统计）；关闭时使用 `NoopCaptureService.INSTANCE`；
3. 插件适配器只依赖 `com.dlz.lens.protocol.plugin`：通过 `CaptureService.begin` 包裹业务调用，从 `CaptureContexts.current()` / `SemanticContext` 读取并填充链路字段与来源锚点；
4. 用 `CapabilityResult` 汇报探测结果，用 `PluginStatusReporter` 汇报实际安装/降级状态。

## 模块边界

- 不引入任何宿主框架依赖（Spring、MyBatis、Servlet 等）；
- 不实现 ThreadLocal、连接代理、字节码增强或任何框架桥接；
- 不接触传输、spool、队列、数据库，不构造 `EventBatch`；
- 不在 `com.dlz.lens.protocol.plugin` 中放置 Caller 推断实现或来源发现逻辑（这些放在插件或 Client）；
- 插件及其单元/契约测试只允许依赖本模块，跨插件与 Client 的联调放在 `test/integration-tests`。

## 构建与测试

```bash
mvn -pl dlz-lens-protocol test
```

现有测试锁定以下契约：

- `ProtocolRoundTripTest`：未知 `ExecuteType` 枚举必须报错而非猜测；`EventBatch` 经 JSON 往返后 `transactionId`、`parentEventId`、`droppedEventCount`、`batchSequence` 保持不变，且 `nplusOneSuspected`、`slowSql`、`rawStackTrace` 等内部字段不出现。
- `CaptureContractTest`：作用域只提交一次并原样传递业务异常；`finish` 抛异常不逃逸到业务且只降级一次；`NoopCaptureService` 不产生任何事件且调用安全。
