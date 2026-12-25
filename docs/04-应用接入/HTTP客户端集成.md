# HTTP 客户端集成

HTTP 出站调用采集插件。

## 功能

- 自动适配 Spring `RestTemplate`、OkHttp、WebClient 和 OpenFeign `Client`。
- 记录方法、归一化 URL、状态码、耗时和错误。
- 传播 `X-Trace-Id`，并保留调用所在的故事、lane 与因果父事件。
- 对 Feign 使用方法元数据补充真实客户端接口和方法来源。

## 用法

使用 Boot 2、Boot 3 或 Boot 4 Starter 时，HTTP 插件已随 Starter 引入，无需重复添加依赖。将客户端交给 Spring 管理以便自动增强。在业务 Bean 内部直接用 `new RestTemplate()` 创建的实例不会因此成为 Spring Bean。

单独使用插件并自行装配时添加以下依赖。

```xml
<dependency>
    <groupId>top.dlzio</groupId>
    <artifactId>dlz-lens-http</artifactId>
    <version>0.9.0</version>
</dependency>
```

手动创建、未交给 Spring 管理的客户端需要自行添加对应 Lens 拦截器。Lens 不采集请求体、响应体、认证头或 Cookie；URL 仍应避免包含敏感信息。
