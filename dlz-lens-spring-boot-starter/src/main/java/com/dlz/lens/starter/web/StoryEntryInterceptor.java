package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.RuntimeTraceContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 故事入口拦截器：在请求进入 Handler 前，把 Spring 解析出的最佳匹配路由模板 {@code BEST_MATCHING_PATTERN_ATTRIBUTE} 与 HandlerMethod 的类/方法名写入当前上下文，无需业务注解。
 */
public class StoryEntryInterceptor implements HandlerInterceptor {
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        RuntimeTraceContext context = RuntimeTraceContext.get();
        if (context == null) return true;
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern != null) context.setRouteTemplate(String.valueOf(pattern));
        if (handler instanceof HandlerMethod) {
            HandlerMethod method = (HandlerMethod) handler;
            context.setEntryClassName(method.getBeanType().getName());
            context.setEntryMethodName(method.getMethod().getName());
        }
        return true;
    }
}
