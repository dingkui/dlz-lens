package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.RuntimeTraceContext;
import org.springframework.core.task.TaskDecorator;

/**
 * 线程池任务装饰器：用 {@link RuntimeTraceContext#wrap} 在任务提交时捕获上下文并在工作线程恢复执行，完成后恢复原上下文并释放异步分支计数；用于 Spring Boot 默认任务线程池。
 */
public class TraceTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        return RuntimeTraceContext.wrap(runnable);
    }
}
