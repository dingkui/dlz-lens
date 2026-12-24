# 异步 Trace

普通 ThreadLocal 不会自动跨线程传播，而且线程池会复用工作线程。Lens 会在提交任务时捕获 Story 上下文，在工作线程执行前恢复，并在任务结束后清理，避免一个用户的故事串到另一个用户。

## 情况一：使用 Spring Boot 默认 `@Async`

Starter 会为 Boot 默认 `applicationTaskExecutor` 安装 `TraceTaskDecorator`。如果业务使用默认执行器，只需要正常开启异步：

```java
@EnableAsync
@SpringBootApplication
public class Application {
}
```

```java
@Async
public void refreshOrder(Long orderId) {
    // 这里的 SQL、HTTP 和 WARN/ERROR 会继续归入发起请求的故事
}
```

无需手工操作 TraceContext。

## 情况二：自定义 `ThreadPoolTaskExecutor`

自定义线程池不会自动继承 Boot 默认执行器的装饰器，创建 Bean 时显式设置：

```java
import com.dlz.lens.starter.web.TraceTaskDecorator;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Bean
public ThreadPoolTaskExecutor orderExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(4);
    executor.setMaxPoolSize(16);
    executor.setQueueCapacity(200);
    executor.setThreadNamePrefix("order-async-");
    executor.setTaskDecorator(new TraceTaskDecorator());
    executor.initialize();
    return executor;
}
```

然后明确指定执行器：

```java
@Async("orderExecutor")
public void refreshOrder(Long orderId) {
}
```

## 情况三：原生 `ExecutorService` 或新线程

提交任务时包装 `Runnable` 或 `Callable`：

```java
import com.dlz.lens.client.context.RuntimeTraceContext;

executorService.submit(RuntimeTraceContext.wrap(() -> service.doWork()));
```

不要在任务内部重新生成 Trace ID，也不要把一次捕获后的包装任务长期缓存后反复执行。

## 验证异步是否生效

1. 调用一个会提交异步任务的 Controller。
2. 等待异步任务结束，最长等待时间由 `story-async-timeout-ms` 控制。
3. 在故事回放中确认异步 SQL/HTTP 与入口请求具有同一 Story Instance。
4. 连续并发调用两次，确认两个请求的异步步骤没有互相串线。
5. 如果请求显示 PARTIAL 或缺失事件，检查异步任务是否在等待阈值内结束。客户端超时会发送已知缺失计数，迟到事件仍可更新 Admin 证据。

```yaml
dlz:
  lens:
    story-async-timeout-ms: 5000
```

事务 ID 和 JDBC 连接 ID 不跨线程传播，因为事务与连接具有线程/资源绑定语义。异步 SQL 可以属于同一请求故事，但不应被误认为仍处于父线程事务中。
