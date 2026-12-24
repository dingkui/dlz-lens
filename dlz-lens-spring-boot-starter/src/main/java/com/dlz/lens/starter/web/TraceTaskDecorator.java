package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.RuntimeTraceContext;
import org.springframework.core.task.TaskDecorator;

/**
 * 将提交任务时的 Lens Trace 上下文传播到线程池工作线程。
 */
public class TraceTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        return RuntimeTraceContext.wrap(runnable);
    }
}
