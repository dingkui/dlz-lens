package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.RuntimeTraceContext;
import java.util.Map;
import org.springframework.beans.BeanWrapper;
import org.springframework.beans.PropertyAccessorFactory;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 业务结果回调（ResponseBodyAdvice）：只检查响应信封结构，不缓冲也不重新序列化响应体。
 *
 * <p>仅在存在请求上下文且响应为 JSON 时，从 Map 或 Bean 的 success/code/message(msg) 字段推断业务失败：success=false 直接标记；否则当存在 message/msg 时，若 code 与配置的 {@code dlz.lens.business-success-code} 不同则记录 code=... 或通用失败描述。自定义 Map/accessor 异常被吞掉，绝不影响响应。</p>
 */
@ControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public final class BusinessResultAdvice implements ResponseBodyAdvice<Object> {
    private final String successCode;

    public BusinessResultAdvice(String successCode) {
        this.successCode = successCode.trim();
    }

    @Override
    public boolean supports(MethodParameter type, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter type, MediaType media,
            Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request,
            ServerHttpResponse response) {
        RuntimeTraceContext context = RuntimeTraceContext.get();
        if (context == null || body == null || !media.getSubtype().endsWith("json")) return body;
        try {
            context.setBusinessFailure(failure(body));
        } catch (RuntimeException ignored) {
            // A custom map or accessor must not prevent the application from responding.
        }
        return body;
    }

    private String failure(Object body) {
        Object flag;
        Object code;
        if (body instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) body;
            flag = map.get("success");
            if (flag instanceof Boolean) return Boolean.FALSE.equals(flag) ? "success=false" : null;
            if (!map.containsKey("message") && !map.containsKey("msg")) return null;
            code = map.get("code");
        } else {
            BeanWrapper bean = PropertyAccessorFactory.forBeanPropertyAccess(body);
            if (!bean.isReadableProperty("code")) return null;
            if (bean.isReadableProperty("success")) {
                flag = bean.getPropertyValue("success");
                if (flag instanceof Boolean) return Boolean.FALSE.equals(flag) ? "success=false" : null;
            }
            if (!bean.isReadableProperty("message") && !bean.isReadableProperty("msg")) return null;
            code = bean.getPropertyValue("code");
        }
        if (!(code instanceof Number || code instanceof String)) return null;
        String value = code.toString().trim();
        if (value.isEmpty() || successCode.equals(value)) return null;
        return value.matches("-?[0-9]{1,9}") ? "code=" + value : "Unexpected business code";
    }
}
