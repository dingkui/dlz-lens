# dlz-lens-plugins

Lens 运行时采集插件的 Maven 聚合器。

## 子模块

| 模块 | 采集内容 |
|---|---|
| `dlz-lens-jdbc` | SQL、批处理、事务边界 |
| `dlz-lens-mybatis` | Mapper 接口、方法与 XML/注解/Provider 来源 |
| `dlz-lens-http` | RestTemplate、OkHttp、WebClient、Feign 出站调用 |
| `dlz-lens-redis` | Spring Data Redis / Lettuce 命令与异步完成 |
| `dlz-lens-logback` | 故事内 WARN/ERROR 日志模板 |

Spring 与 Servlet 桥接位于两个 Starter，共用 client 运行时。

## 用法

该模块是 `pom` 聚合器，不能作为运行时依赖。业务应用优先使用 Boot Starter；只有在定制组合时才单独选择插件。每个插件都依赖 `dlz-lens-protocol`，并遵守“采集失败不改变业务结果”的原则。

新增插件请阅读[插件开发指南](../docs/07-开发指南/插件开发指南.md)。
