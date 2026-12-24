# 采集控制与 Redis

Lens 默认保留所有请求并捕获 Caller 与调用栈。排查高流量应用时，可以按请求采样或临时开启一段采集窗口。关闭采集不会关闭消费者：已经入队的记录仍会处理，业务连接和客户端保持原有生命周期。

```yaml
dlz:
  lens:
    enabled: true
    server-url: http://lens-admin:8090
    token: ${LENS_TOKEN}
    capture-enabled: true
    sample-rate: 0.25
    stack-strategy: ERROR_SLOW
    capture-duration-ms: 60000
    source-roots:
      - D:/projects/order-service/src/main/java
```

`sample-rate` 为 0 至 1，默认 1。采样以 `storyInstanceId` 为单位，同一请求内的事件共享决定，异步分支沿用该 ID。未被选中的请求不会形成一个“没有 IO”的完整基线。未关联请求的独立事件以事件 ID 采样。设置为 0 时，创建记录的阶段不捕获调用栈。

配置中的 `capture-duration-ms` 为 0 时持续采集，1 至 86400000 时限时采集。计时从 collector 创建开始，到期后停止接收新事件。`startTemporaryCapture` 临时覆盖当前策略，到期自动恢复覆盖前的开关、采样率、堆栈策略和仍有效的截止时间。显式 `pauseCapture` / `resumeCapture` 取消临时窗口；恢复采集使用配置的采样率/堆栈策略并持续采集。如果一个已采集请求被暂停、到期或队列丢弃打断，其故事标记为 `PARTIAL`，不会进入完整故事基线。

以上配置和 ClientCaptureRuntime API 在业务客户端生效。Admin 页面只读展示接收状态，不提供采集控制。

| stack-strategy | Caller | 完整调用栈 |
| --- | --- | --- |
| `FULL`（默认） | 保留 | 保留 |
| `CALLER` | 保留 | 不保留 |
| `ERROR_SLOW` | 保留 | 仅错误和达到慢阈值的事件保留 |
| `NONE` | 不捕获 | 不捕获 |

`CALLER` 和 `ERROR_SLOW` 仍然需要在发起 IO 的业务线程取得栈快照，区别在完整栈帧对象的保留与转换。不要将这两种策略描述为“零栈捕获开销”。错误的 cause/suppressed 异常链独立脱敏并有数量和栈帧上限。

核心 API 可用于不依赖控制台的接入：

```java
runtime.startTemporaryCapture(60000, 0.25, "ERROR_SLOW");
runtime.pauseCapture();
runtime.resumeCapture();
Map<String, Object> state = runtime.getCaptureStatus();
```

状态包含采集截止时间、剩余时长、接收总量、按 `sampledOut` / `capturePaused` / `queueFull` / `overload` / `sanitization` 拆分的丢弃次数，以及 `newRecord` 和 `collect` 调用的实际计时。平均开销是这些 collector 调用的均值，排除了业务执行与异步消费，也不是端到端性能基准。

## Spring Data Redis / Lettuce

两套 Starter 均包含 `dlz-lens-redis`。Redis 客户端依赖由业务应用提供；没有 Redis 依赖时不装配相关代理。设置 `dlz.lens.enabled=true` 后，Spring Data 的 `RedisConnectionFactory` Bean 自动包装，`RedisTemplate` / `StringRedisTemplate` 的同步命令以及 `LettuceConnectionFactory` 都适用。可用 `dlz.lens.capture.redis=false` 关闭 Redis 接入。

原生 Lettuce 的 `StatefulRedisConnection` Bean 也会包装其 `sync()` / `async()` 命令接口。手工创建的连接需要显式包装：

```java
StatefulRedisConnection<String, String> observed = LensLettuce.wrap(connection, collector);
String value = observed.sync().get("order:42");
RedisFuture<String> future = observed.async().get("order:42");
```

异步调用在发起线程捕获请求 ID 与 Caller，并在原 future 完成时记录耗时及错误；返回给业务的仍是原 future。关联请求等待异步操作完成（受故事异步超时限制），异常与取消不会被吞掉。

记录只包含命令名、耗时、Caller、事务/请求上下文和成功状态，不保存 key、value、命令参数或返回内容。相同 key 的读取关联使用进程随机盐的 HMAC-SHA256 指纹，指纹不会参与故事类型身份；它只用于当前进程证据中的重复读检测，不能跨重启恢复 key 的关联。多 key 命令、未知自定义 key 编码不会产生单 key 指纹。

慢 Redis 命令产生 `SLOW_REDIS` finding。同一请求对相同命令和 key 指纹的读取达到 `n-plus-one-threshold` 时产生 `REDIS_REPEATED_READ` finding，并附带具体事件 ID 与耗时。它提示一次请求内可能存在可合并的重复 IO，是否能缓存或批量读取仍需业务语义确认。

管道与 Redis 事务中的排队命令加 `REDIS_QUEUED` 标签。排队返回 null 不代表未命中，此时单条耗时是排队调用耗时，不能当作服务端执行耗时；提交/刷新调用提供总等待证据。Reactive Redis / Lettuce `reactive()`、持续 Pub/Sub 消息和手工绕过代理的 native connection 不在本适配器采集范围内。

## Redis 阻塞等待

BLPOP、BRPOP、BRPOPLPUSH、BLMOVE、BZPOPMIN、BZPOPMAX、BLMPOP 和 BZMPOP 不使用普通慢调用阈值。能从客户端方法首个数值参数取得等待秒数时，记录 REDIS_WAIT_MS。实际耗时超出等待时间超过 500 毫秒且超出比例大于 20% 时标慢。无限等待、旧版本和未取得超时参数时不推测超时，执行失败仍标错。

实时 IO 可筛选请求内或后台事件。默认按应用、线程、命令、可用的键指纹、调用位置和等待时长合并当前列表中的正常后台等待。次数只统计当前筛选缓冲区，时间与耗时取最新一次。关闭合并即可查看每次事件。失败与超时事件始终独立。此操作只影响列表展示，不减少上报或存储量。
