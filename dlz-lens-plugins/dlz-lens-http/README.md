# dlz-lens-http

RestTemplate、OkHttp、WebClient、Feign 出站调用采集插件。完整构建、配置和运行说明见[完整文档](../../docs/04-应用接入/HTTP客户端集成.md)。

## 设计要点

1. **统一事实结构**：四种客户端共用 `HttpCaptureMetadata` 写入 `HttpDetails`，事件类型统一为 `ExecuteType.HTTP`，数据源名称区分 `http`（RestTemplate）、`okhttp`、`webclient`、`feign`。
2. **最小采集**：只记录方法、URL（截断 2000 字符）、状态码、原因/头白名单（`content-type`、`content-length`、`accept`），绝不读取请求/响应体，也不采集 Authorization / Cookie。
3. **跨应用链路透传**：调用前将当前 traceId 写入 `X-Trace-Id` 请求头，下游应用读取后复用同一 Trace；写头失败只上报降级，不影响请求。
4. **零开销直通**：collector 通过 `ObjectProvider` 懒解析，null 或未启动时直接执行原始调用。
5. **失败隔离**：每个采集步骤独立 try/catch，失败上报 `captureFailed("http.*")`；业务返回值、原始异常与响应流保持不变。
6. **同步/异步结束语义**：同步客户端用 try/finally 或 catch 结束；WebClient 在响应、错误、取消回调中结束，使用 `AtomicBoolean` 保证只完成一次。

## 实现方法

### 适配器总览

| 客户端 | 实现类 | 接入方式 | 状态判定 |
|---|---|---|---|
| RestTemplate | `LensClientHttpRequestInterceptor` | `ClientHttpRequestInterceptor`；`RestTemplateBeanPostProcessor` 插到拦截器列表首位 | 状态码 < 400 且无异常 |
| OkHttp | `LensOkHttpInterceptor` | `Interceptor`；`OkHttpClientBeanPostProcessor` 用 `newBuilder()` 追加（客户端不可变） | 状态码 < 400 且无异常 |
| WebClient | `LensExchangeFilterFunction` | `ExchangeFilterFunction`，加入 WebClient 过滤器链 | `doOnNext` 中状态码 < 400；`doOnError` / `doOnCancel` 记失败 |
| Feign | `LensFeignClient` | 装饰 `feign.Client`；`FeignClientBeanPostProcessor` 包装 Bean（纯 feign-core 场景） | 状态码 < 400 且无异常 |

BeanPostProcessor 都做了幂等判断（检查已有拦截器类型或已包装类型），并配合 `ObjectProvider` 避免 Bean 创建顺序耦合。

### 关键实现细节

- **请求元数据**：`HttpCaptureMetadata.request` 写入方法、URL、白名单请求头；请求体字节数优先取已知长度（RestTemplate 的 `body.length`、Feign 的 `body().length`），否则回退解析 `content-length` 头，未知为 -1。响应侧写入状态码、白名单响应头与声明的响应体长度。
- **响应头处理**：头部名统一小写，多个值用 ", " 拼接并截断到约 256 字符。
- **WebClient 兼容性**：Spring 5 与 Spring 6 中 `statusCode()` 返回类型不同，代码使用两代签名一致的整型方法 `rawStatusCode()`；响应式调用不在返回 `Mono` 时提前结束采集。
- **取消语义**：WebClient 被取消时以 `CancellationException` 记录失败事实，但不改变 Reactor 的取消状态。
- **Feign 来源增强**：`enrichFeignMetadata` 通过反射读取 `RequestTemplate.methodMetadata` 的 `targetType`、`configKey`、`template.url`，填充 `frameworkOwner / frameworkMethod / frameworkRouteTemplate`，并生成 `FRAMEWORK_OWNER` 类型、`FEIGN_METADATA` 来源、置信度 0.98 的 `SourceAnchor`；Feign 各版本 API 差异通过反射失败静默降级，URL 采集仍可用。
- **WebClient 快照**：`filter` 方法在调用前创建采集记录，异步管道结束时统一 finish；取消/异常同样结束。
- **Caller 解析**：`LensClientHttpRequestInterceptor` 保留 `caller()` 栈帧扫描辅助方法（过滤 Lens、Spring、JDK 帧）。

### 如何接入

业务应用通过 Boot Starter 自动获得上述采集；独立使用时可手动注册拦截器/过滤器，或调用 `LensFeignClient` 装饰自定义 `feign.Client`。注意 Spring Cloud OpenFeign 的 Client 通常在子上下文中创建，需在 `Feign.Builder` 上显式使用 `LensFeignClient`。