# 后台任务与 AI 排障

遇到“接口返回正常，任务却没完成”，先找入口记录，再查实际处理的那次执行。一次提交、定时扫描、消息处理和失败重试可能有不同的执行 ID。

## 在控制台定位

1. 打开 **运行记录**，先选应用和来源。查定时扫描选“定时任务”，查消费选“队列”或“消息”。触发一次操作，等新现场出现在列表中后点击「暂停刷新」，可按时间、异常、任务名、表名或类名搜索已有记录。
2. 用“执行失败”找抛错或明确业务失败的执行。用“含错误事件”查内部失败后被捕获的 IO。“已返回”只表示同步方法已正常返回，无法确认消息已 ACK 或最终业务状态。
3. 从详情点 **查看关联执行**，跨应用按关联 ID 精确查找。右侧按开始时间排列当前页的执行，查看不同 ID 的处理结果、SQL 和调用位置。同一毫秒的记录无法确定先后，重复出现也不能单凭次数判定是重试。
4. 点 **同任务执行** 查同一应用和来源下的相似入口。从 **入口分析** 查看实际路径，在 **执行对比** 里选两份已保存、场景和输入一致的证据。耗时未归因的部分需要进一步核对业务日志、未接入的客户端、等待和计算。

列表仅覆盖保留期内已上报的执行。没有结果时先重置筛选，再看采集状态、应用名、采样、代理条件和上报连接。暂停刷新不会停止采集。

## Spring 自动采集

先升级 Admin 再升级业务端 Starter，沿用已配置的 server-url 和 token。Boot 2、Boot 3 和 Boot 4 使用相同开关。

```properties
dlz.lens.enabled=true
dlz.lens.tasks.enabled=true
```

第二项默认关闭。它复用 Spring 代理，适用于可代理 Bean 上对外调用的 public、非 static、非 final、同步 void 方法。需要实际启用相应调度或监听框架，Lens 不负责启动任务。

| 方法注解 | 来源 | 一次记录代表 |
| --- | --- | --- |
| @Scheduled | SCHEDULED | 一次扫描调用，包括无结果的扫描 |
| @EventListener | EVENT | 一个监听方法 |
| @KafkaListener、@RabbitListener | MESSAGE | 一次监听调用，批量监听为一批 |

自调用、私有方法、final 类、@Async、Future 和响应式返回值不在自动采集范围。没有可用代理时用显式入口。注解采集不会从参数解析消息内容或自动读取消息头。避免在同一处理边界同时使用注解和显式包装。

## 显式记录队列处理

已启用 Lens 时可注入 `com.dlz.lens.client.capture.LensTasks`。触发类型为 `com.dlz.lens.protocol.model.TriggerType`。下面的示例假定业务已有 queue 和 handler，任务元数据携带提交时保存的关联 ID。

```java
var job = queue.poll();
if (job != null) {
    tasks.run(TriggerType.QUEUE, "pipeline.consume", job.getCorrelationId(),
              () -> handler.accept(job));
}
```

- 只包围实际处理。空轮询、阻塞等待和整个工作循环不应包装成一次任务。需要返回值或抛受检异常时，使用 `tasks.call(type, name, correlationId, () -> handler.process(job))`。
- 业务异常会原样抛出。在包装外按原有逻辑处理重试、回滚和确认。包装内吞掉的异常不能自动识别为业务失败。自定义消息消费可用 MESSAGE，手动补偿可用 MANUAL。
- 任务名使用 1 至 240 个英文字母、数字、点、下划线、美元符号或短横线。入口路径形如 `/task/pipeline.consume`。避免放入用户数据、参数、令牌、订单号等动态内容。名称不合法时仍执行业务，跳过任务记录。
- 同线程传 null 会继承当前关联 ID，没有上层执行时生成新 ID。跨线程或进程时，可在提交处读取 `com.dlz.lens.client.context.RuntimeTraceContext.currentTraceId()`，用已有业务元数据随任务传递。显式 ID 只接受 8 至 64 位英文字母、数字、下划线或短横线。无效值按未提供处理。每次重试传相同关联 ID，Lens 仍会分配新的执行 ID。
- 总开关关闭时没有 LensTasks Bean。需要兼容这种部署时，通过 Spring 的 `ObjectProvider<LensTasks>` 获取，使用 `provider.getIfAvailable(() -> new LensTasks(null))` 作为直通实现。未启动上报时业务照常执行。

## 业务方法观察

HTTP 200 后业务仍可能拒绝回执。要判断失败发生在发送请求还是处理结果时，可以在客户端启用方法采集。先升级 Admin 和 Starter，给少量目标类添加白名单，然后重启客户端。

```yaml
dlz:
  lens:
    enabled: true
    method:
      enabled: true
      includes:
        - "com.example.orders.remote.OrderClient.*"
        - "com.example.orders.remote.InventoryClient.*"
```

保留原来的上报配置。也可只写一个方法，如 `com.example.orders.remote.OrderClient.submitOrder`。匹配实现类的完整名称和方法名，同名重载一起匹配。星号只支持整个方法名。先删掉不需要的类，再用准确的方法名减少事件数量。关闭 method.enabled 后重启即可停止新增方法事件。

在“运行记录”中搜索方法名，点开执行时间线。业务方法下方缩进显示同一同步范围内采集的 HTTP、SQL 和其他子调用。比如 HTTP 返回 200，回执中状态为 FAILED，业务方法可能显示 OrderRejectedException。外层捕获了该异常时，整次执行可能仍正常返回，可用“含错误事件”检索。方法耗时包含内部调用，未归因估算不将 METHOD 耗时重复计入。用“慢方法”可以筛选达到现有慢调用阈值的样本。

只记录现有执行内经过 Spring 代理的同步公开方法，不能通过这个开关单独建立一次执行。自调用、静态或 final 方法、未托管实例、@Async 和 Future 返回值不在观察范围。异步结果和响应式流的完成状态不能由同步返回判断。方法事件记录名称、耗时、异常类型，不读取入参、返回值及异常正文。原有 HTTP 与 SQL 插件独立工作，未接入的网络客户端只能看到外层方法耗时。

MCP 的 get_request_evidence 返回 records 时，type 为 METHOD 的记录以 sql 字段承载方法名称，子事件用 methodEventId 指向外层方法的 id。使用 eventId 和 includeRelated 可查看直接关联的证据。parentEventId 仍表示原有的事件先后关系。调用 search_requests 时可设置 finding 为 SLOW_METHOD。

## 让 AI 用只读 MCP 调查

按[助手接入说明](../05-AI辅助排障/README.md)配置后，可以这样提问。

> 查一下 pipeline.consume 最近的队列失败。用关联 ID 找提交、扫描、其他处理和可能的重试。列出每次执行的时间、执行 ID 和结果，打开失败样本核查异常与 SQL。把已观察事实、推测和缺失证据分开写。

可复核的调用顺序如下。

1. `check_connection` 检查接入。用 `search_requests` 查询 `{"triggerType":"QUEUE","finding":"FAILED","keyword":"pipeline.consume"}`。可增加 appName、from、to、minDurationMs 和 maxDurationMs。
2. 取一条结果的 distributedTraceId，单独用该字段精确检索关联执行。移除来源和失败条件才能看到其他环节。按需分页。
3. 将 storyInstanceId 作为 `get_request_evidence` 的 requestId。先确认 evidenceStatus 与 timing，再查 records 和 errors。如果 2090 ms 中只采到 8 ms 的调用，至少约 2082 ms 未归因。事件可能重叠，不能将差值等同于 CPU 时间。
4. 选定可比样本后调用 `compare_requests`。MCP 不消费消息、不重放任务，也无法补回未采集的事件。
