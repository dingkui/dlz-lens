# dlz-lens-redis

Spring Data Redis 与 Lettuce 同步/异步命令采集插件。配置与运行说明见[采集控制与 Redis](../../docs/06-参考手册/采集控制与Redis.md)。

## 设计要点

1. **绝不记录原始数据**：不存原始 key、value、命令参数和返回体；只记录规范化命令名（如 GET/HGET）与单个 key 的加盐 HMAC-SHA256 指纹 `redisKeyFingerprint`。指纹用于识别“是否重复访问同一 key”，盐在 JVM 启动时随机生成、不输出、不持久化，因此不能跨进程关联。
2. **两种适配路径**：
   - Spring Data Redis：包装 `RedisConnectionFactory` 返回的 `RedisConnection` 及其 `*Commands` 子接口；
   - 原生 Lettuce：显式包装 `StatefulRedisConnection` 的 `sync()` / `async()` 命令接口。Reactive 命令保持不变。
3. **阻塞命令正确归因**：BLPOP/BRPOP/BRPOPLPUSH/BLMOVE/BZPOPMIN/BZPOPMAX/BLMPOP/BZMPOP 会挂起线程；采集时把超时参数记为 `REDIS_WAIT_MS=` 标签，交由协议层 `EventRecord.exceedsSlowThreshold` 扣除等待时间后判定真实慢命令。BLPOP/BRPOP 返回 null 且非队列模式时打 `REDIS_NULL_RESULT` 标签。
4. **防重入与采集抑制**：`RedisCommandEvidence.IN_COMMAND` ThreadLocal 标记采集执行中，避免适配器内部调用再次产生事件；`CaptureContexts.isSuppressed()` 或未启动时直接返回。
5. **异步正确结束**：Lettuce 异步命令返回 `CompletionStage`，在 `whenComplete` 中结束采集，并用 `AtomicBoolean` 保证只结束一次；调用前捕获 `ContextSnapshot`，完成时释放，使异步完成链路能延续上下文。
6. **失败隔离**：包装、记录与上下文操作失败均只调用 `captureFailed("redis.*")`，业务命令结果、异常与连接生命周期保持不变。

## 实现方法

### 结构

```mermaid
flowchart LR
    CF[RedisConnectionFactory] -->|RedisConnectionFactoryBeanPostProcessor| F[工厂代理]
    F -->|getConnection| RC[LensRedisConnection]
    RC -->|*Commands / sentinel 递归包装| RC
    RC --> EV[RedisCommandEvidence]
    L[StatefulRedisConnection] -->|LettuceConnectionBeanPostProcessor 或显式 wrap| LL[LensLettuce]
    LL -->|sync / async 返回命令代理| EV
    EV --> CR[CaptureRecord: 命令名 + key 指纹 + 标签]
```

### RedisCommandEvidence（公共证据工具）

- `begin(collector, operation, args)`：创建 `ExecuteType.REDIS` 记录，`operationType` 为规范化命令名；`execute` 方法时以第一个参数（命令名）为准；命令名需匹配 `[A-Z][A-Z0-9._]{0,40}`，否则归为 `COMMAND`；为阻塞命令记录 `REDIS_WAIT_MS`，为单个 key 计算指纹。
- `fingerprint(key)`：支持 `byte[]`、单元素 `byte[][]`、`String`、`ByteBuffer`；多 key（如 MGET）无法证明是同一 key 的重复访问，返回 null。
- `finishResult(...)`：补充 `REDIS_NULL_RESULT` 标签后调用 `finish`；`finish` 内部捕获所有异常并上报降级。

### Spring Data Redis 适配

- `RedisConnectionFactoryBeanPostProcessor`：使用 `ProxyFactory` 包装工厂，可子类化时启用 CGLIB（`setProxyTargetClass(true)`）以保持按具体实现类注入的兼容性；已为 JDK 动态代理或 final 类时回退接口代理；用 `WeakHashMap` 记录已包装代理，避免重复包装与内存泄漏。只拦截 `getConnection` / `getClusterConnection` 的返回值。
- `LensRedisConnection`：动态代理同时实现目标类全部 public 接口（`RedisConnection` 是基础契约），因此业务强转为集群/命令子接口也能工作；对 `*Commands` 与 `getSentinelConnection` 返回对象递归包装；`is*`、`getNative*`、`close`、`openPipeline`、`getConnection` 等查询/生命周期方法直接放行；命令执行前读取 `isPipelined/isQueueing`，为 true 时打 `REDIS_QUEUED` 标签；finally 中结束采集。

### 原生 Lettuce 适配

- `LensLettuce.wrap`：幂等包装 `StatefulRedisConnection`，代理 `sync()`/`async()` 返回的命令接口；创建命令代理失败时上报降级并返回原始对象。
- `LensLettuce.execute`：过滤 `Object` 方法与 `getStatefulConnection`、`setTimeout`、`getTimeout`、`close`、`isOpen`、`dispatch` 等非命令方法；命令同步抛出异常时结束采集并释放快照后原样抛出；返回 `CompletionStage` 时注册 `whenComplete`，解包 `CompletionException` 获取真实 cause 并结束采集。
- `LettuceConnectionBeanPostProcessor`：自动包装容器中的 `StatefulRedisConnection` Bean；未启用采集时返回原 Bean。

### 测试与接入

插件本身仅依赖协议；与真实 Client、Spring Data Redis/Lettuce 的集成验证位于 `test/integration-tests`。接入方式：Spring Data Redis 由 Starter 自动注册工厂后置处理器；直接使用 Lettuce 时注册 `LettuceConnectionBeanPostProcessor` 或显式调用 `LensLettuce.wrap`。