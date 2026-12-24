# Logback 故事关联

两个业务 Starter 已包含 Logback 增强，按业务端已有依赖自动装配。不需要修改 `logback-spring.xml`，也不要手工添加 Appender。默认只把活动故事中的 WARN 和 ERROR 消息模板作为高价值步骤关联起来。

采集带重入保护，失败不会改变业务日志调用；不读取格式化参数、MDC 或完整异常正文。

## 第一步：保留默认配置或显式配置

```yaml
dlz:
  lens:
    enabled: true
    capture:
      logback: auto
    log:
      min-level: WARN
```

高吞吐应用建议保持 WARN。只有明确需要时才调整级别。

## 第二步：按参数化日志正常记录

```java
log.warn("order {} failed for customer {}", orderId, customerEmail);
```

Lens 只保存：

```text
order {} failed for customer {}
```

它不会读取 `orderId`、`customerEmail`、格式化后的完整消息、MDC 或异常正文。动态值不同的日志因此仍属于同一个规范步骤。

不要把变量直接拼进模板：

```java
// 不推荐：变量已经成为模板正文，Lens 无法把它可靠归一化
log.warn("order " + orderId + " failed");
```

## 第三步：验证日志进入故事

1. 从 Controller 发起一次会执行 `log.warn` 或 `log.error` 的请求。
2. 打开 `/lens`，进入该请求的故事回放。
3. 确认出现 `LOGGING_EVENT` 步骤。
4. 确认显示的是消息模板，不含真实参数值。
5. 确认 Caller 指向业务日志代码，而不是 Logback 内部类。

## 没有日志步骤时

按顺序检查：

1. 日志是否发生在活动 Web Story Context 中；启动日志和普通后台任务默认不采集。
2. 级别是否达到 `dlz.lens.log.min-level`。
3. 项目实际日志实现是否为 Logback。
4. `dlz.lens.capture.logback` 是否被其他 profile 关闭。
5. 异步日志是否正确传播 Trace，参见[异步 Trace](异步Trace.md)。

如果业务日志模板本身包含手机号、Token 等隐私数据，应先从源头修正模板。Lens 的模板采集边界不能替代业务日志规范。
