package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.RuntimeTraceContext;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 故事入口拦截器测试：验证记录路由模板与 HandlerMethod 类/方法名。
 */
class StoryEntryInterceptorTest {
    @Test
    void capturesRouteTemplateAndHandlerMethod() throws Exception {
        RuntimeTraceContext context = new RuntimeTraceContext();
        RuntimeTraceContext.bind(context);
        try {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders/42");
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/orders/{id}");
            Handler handler = new Handler();
            HandlerMethod method = new HandlerMethod(handler, Handler.class.getMethod("get"));
            new StoryEntryInterceptor().preHandle(request, new MockHttpServletResponse(), method);
            assertEquals("/orders/{id}", context.getRouteTemplate());
            assertEquals(Handler.class.getName(), context.getEntryClassName());
            assertEquals("get", context.getEntryMethodName());
        } finally {
            RuntimeTraceContext.unbind();
        }
    }

    static class Handler { public void get() {} }
}
