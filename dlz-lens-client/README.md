# dlz-lens-client

Lens 客户端采集运行时：为插件提供 `CaptureService` 实现，负责事件创建、采样、脱敏、有界排队、上下文传播与后台上报。

本模块只做**采集侧**：不包含查询存储、Story Catalog 或分析引擎（这些属于 `dlz-lens-admin`）。

## 设计目标

1. **业务线程极轻**：业务线程只做 O(1) 的上下文读取、采样决策、脱敏和入队；调用栈/源码路径解析、网络发送、磁盘 IO 全部在后台线程完成。
2. **失败隔离**：运行时或传输任何异常都不能改变业务返回值/原始异常，也不能让业务线程阻塞。
3. **隐私默认安全**：事件在进入异步队列之前完成脱敏；默认不采集参数真实值、不生成 bound SQL、掩码 SQL 字面量、不记录敏感头。
4. **可观测且可控**：支持请求级稳定采样、暂停/恢复、临时采集窗口、状态快照与诊断。

## 模块结构

| 包 | 职责 | 关键类 |
| --- | --- | --- |
| `api` | 业务手动埋点 | `LensTools` / `LensTools.Step` |
| `capture` | 采集核心与运行时实现 | `ClientCaptureRuntime`、`CaptureControl`、`CallerResolver`、`SourceAnchorResolver`、`SourcePathResolver`、`SqlContext`、`CaptureSuppression`、`LensTasks` |
| `config` | 纯 POJO 配置 | `CaptureConfig`、`LensClientProperties`、`AdminEndpoint` |
| `context` | 追踪上下文与完成事实 | `RuntimeTraceContext`、`ClientContextAccess`、`TraceCompletions`、`BuildIdentities`、`StoryScenarioContext`、`LensLogContext` |
| `security` | 出进程前脱敏 | `LensSanitizer`、`DefaultLensSanitizer`、`SqlParameterBinder` |
| `transport` | 异步上报与磁盘缓冲 | `EventTransport`、`RemoteHttpEventTransport`、`FileEventSpool`、`LineDelivery` |

## 核心设计思路

### 1. 采集管线：业务线程测量，后台线程做重活

```mermaid
flowchart LR
    P[插件] -->|newRecord / finish| R[ClientCaptureRuntime]
    R -->|采样 + 脱敏 + 入队| Q[(有界队列<br/>ArrayBlockingQueue)]
    Q -->|dlz-lens-client 线程| D[drain: 聚合/解析栈与源码/来源锚点]
    D --> T[EventTransport]
    T --> W[dlz-lens-event-transport 线程]
    W -->|批量 + gzip + 确认校验| S[Admin /api/ingest/v1/events]
    W -->|失败/性能模式| SP[FileEventSpool / LineDelivery]
```

- `newRecord`：设置类型/SQL/operationType，从当前线程 `RuntimeTraceContext` 填充链路字段并推进因果链，按栈策略采集调用方与原始栈，记录本次创建开销采样。
- `finish`：计算耗时、设置成败、失败时展开有界异常图（`CaptureRecord.markFailed`），调用 `collect`。
- `collect`：检查运行/抑制/暂停状态 → 采样 → **脱敏** → 入有界队列。队列满按 `queueFull` 计数丢弃。
- 后台 `drain`：逐条解析调用栈、补全源码绝对路径、构建 Caller V2 来源锚点，再发布给传输层。

### 2. 采样与运行时策略（`CaptureControl`）

- 采样以请求故事为单位（`storyInstanceId` 缓存决策），同一请求内所有事件一致；无故事时退回按事件 ID 采样。
- 使用 FNV-1a 哈希把请求 ID 映射到 [0,1) 与采样率比较，保证同一 ID 在跨进程/重试时可复现。
- 策略对象不可变，当前策略为 volatile 引用；临时采集（`startTemporaryCapture`）通过带过期时间的策略链实现，到期自动回溯到先前策略；`pauseCapture`/`resumeCapture` 回到配置默认。
- 按原因统计丢弃数（sampledOut / capturePaused / queueFull / overload / sanitization / transport），并在状态快照中给出平均创建开销。
- 栈策略：`FULL`（调用方+完整栈）、`CALLER`（只解析调用方）、`ERROR_SLOW`（仅错误/慢事件输出栈）、`NONE`（不采栈）；`stackFilterEnabled` 时把栈压缩为业务帧与框架边界帧。

### 3. 调用方与来源证据

- `CallerResolver` 不依赖固定栈深度：从栈顶扫描，跳过排除包（默认覆盖 JDK、Spring、MyBatis、连接池、代理类）与动态代理特征，取第一个业务帧；配置 includePackages 时要求匹配。找不到时返回 null，**不伪造**调用方。
- `SourceAnchorResolver` 把已有证据转为统一锚点：Caller → `BUSINESS_ORIGIN`（一方业务包 0.95 / 非框架帧 0.65）；调用栈 → 最多 3 个 `DIRECT_CALLER`（置信度递减）；MapperLocation → `FRAMEWORK_OWNER` / `DEFINITION_SITE` / `EXECUTION_SITE`；Feign framework 字段 → 0.98 `FRAMEWORK_OWNER`；最后依次调用 `SourceAnchorContributor`（ServiceLoader 发现，按 order 排序）补充证据。
- `SourcePathResolver` 把类名/文件名解析为真实存在的本地源码绝对路径：先查显式源码根映射，再根据 classpath 的 .class 位置向上探测 Maven/Gradle 的 src/main/java、src/test/java 等布局；结果缓存（上限 1 万条），拒绝路径穿越字符。

### 4. 脱敏在入队之前

`DefaultLensSanitizer` 是出进程前的最后一道防线：

- SQL 默认把字符串/数字字面量替换为 `?`，并清理敏感赋值（password/token/authorization/cookie 等）；
- HTTP URL 去除用户凭据、query 参数值与 fragment，只保留头部白名单（content-type/content-length/accept）并再次脱敏；
- Redis 只留命令名与 64 位十六进制 key 指纹（否则清空）；MQ 只留首个 token；
- 参数默认输出 `[masked]` 计数；`MaskedValue` 永不还原；只有显式开启 captureParameters/captureBoundSql 才保留清理后的值/回填 SQL；
- 异常图最多 8 节点，校验 parentIndex/relation，消息与栈帧限长并清理；最后调用 `clearParamArray()` 丢弃原始参数数组。

### 5. 追踪上下文与异步传播（`RuntimeTraceContext`）

- 基于 ThreadLocal 绑定；标识分层：`traceId`（分布式关联）、`storyInstanceId`（本地请求实例，不信任入站头）、`segmentId`、`laneId`（异步分支 `async-N`）、`inheritedParentEventId/lastEventId`（因果链）、`methodEventId`。
- 异步提交时 `capture()` 生成不可变 `TraceSnapshot`：分配 childLaneId、记录父事件、累加 `activeAsync`；目标线程 `activate()`/`wrap()` 重放并在结束时恢复原上下文、`snapshot.complete()` 递减计数（AtomicBoolean 幂等）。未执行的快照也需 complete，否则完成事实会等到超时标记缺失。
- `LensTasks` 为定时任务/消息消费等非 HTTP 入口创建独立故事并自动提交完成事实；`StoryScenarioContext` 保存场景标签并随完成事实输出（有界 + TTL + 标识符校验）。
- `CaptureSuppression` 用嵌套深度 ThreadLocal 抑制 Lens 自身 IO（上报 HTTP、spool 写入）进入故事。

### 6. 请求完成事实

`completeTrace` 生成 `TraceCompletion` 并放入等待列表，后台线程在无活跃异步分支或到达 deadline（`storyAsyncTimeoutMs`）时发出；`droppedEventCount` 累计该故事丢弃数，异步未完成额外 +1 表示缺失。HTTP 2xx 但存在业务失败标记时记录 `BusinessFailure`。

### 7. 传输与可靠性（`RemoteHttpEventTransport`）

- 业务线程入有界队列（容量默认 20000，性能模式 5000）；后台线程组批（默认 200，性能模式 500）并 gzip 发送；默认 30 秒发空批次心跳上报安装状态。
- **确认规则**：HTTP 200 且 `bootId`/`batchSequence` 匹配、`rejectedCount=0`、计数完整（accepted+duplicate=总数）、非空批次 `durable=true` 才视为成功；否则重试最多 2 次（退避 + 抖动，尊重服务端 retryAfter）。
- 仍失败则写 spool（`FileEventSpool`，普通模式）或 LineDelivery（性能模式，JSONL 分段 + 文件接管端点，GZIP + SHA-256 摘要校验）；确认后才删除分段。spool 只是投递缓冲，不是本地故事库。
- 关闭时排空队列，尽可能把待发数据写入 spool 后再退出。

### 8. 性能模式

性能模式下启用 `LineDelivery`（NDJSON 分段文件 + `/files` 批量接管）并调整默认批量/刷新/队列值；`ClientCaptureRuntime` 开启 `performanceEnabled` 时会把同一调用点的“空结果阻塞 Redis 等待”聚合成一条样本，附加 `REDIS_IDLE_COUNT/TOTAL_MS/LAST` 标签，每分钟或关闭时输出，避免空闲阻塞命令刷屏。

## 典型用法

由 Boot Starter 自动装配；独立集成时：

```java
CaptureConfig config = new CaptureConfig();
config.setAppName("order-service");
config.setSourceRoots(Collections.singleton("D:/work/order-service"));

ClientCaptureRuntime runtime = new ClientCaptureRuntime(config);
LensClientProperties transportConfig = new LensClientProperties();
transportConfig.setServerUrl("https://lens.example.com");
transportConfig.setToken("...");
runtime.setRemoteEventTransport(new RemoteHttpEventTransport(transportConfig));
runtime.start();

// 非 HTTP 入口（如定时任务）
LensTasks tasks = new LensTasks(runtime);
tasks.run(TriggerType.SCHEDULED, "com.example.OrderJob.sync", null, () -> { /* ... */ });

// 业务手动步骤
LensTools tools = new LensTools(() -> runtime);
try (LensTools.Step step = tools.step("order.validate")) {
    step.attribute("channel", "APP");
}

runtime.close();
```

## 模块边界

- 不查询存储、不维护 Story Catalog、不计算 N+1 或故事（属于 Admin）；
- 插件不能导入本模块实现，只能通过 `dlz-lens-protocol` 的 `plugin` 契约交互；
- 业务线程不做阻塞网络/磁盘 IO。

## 构建与测试

```bash
mvn -pl dlz-lens-client -am test
```

测试覆盖：调用方黄金集（`CallerGoldSetTest`）、采样/暂停/临时策略（`CaptureControlTest`）、运行时生命周期与队列溢出/异步等待（`ClientRuntimeLifecycleTest`）、脱敏规则（`DefaultLensSanitizerTest`）、异步上下文传播（`TraceContextAsyncTest`）、传输确认/重试/spool/心跳（`DeliveryAcknowledgementTest`、`ClientHeartbeatTest`、`LineDeliveryTest`、`RemoteTransportDiagnosticsTest`）等。
