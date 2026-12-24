package com.dlz.demo.config;

import com.dlz.demo.mapper.SysMapper;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 模拟 dlz-admin PRD A.4.1 的 API 异步日志：
 * <ul>
 *   <li>afterCompletion 中异步写 admin_api_log（不阻塞请求线程）</li>
 *   <li>traceId 取自 lens 的 RuntimeTraceContext（业务线程捕获，异步线程传播）
 *       —— 即 PRD 验收标准"trace_id 在请求-异步任务间正确传递"</li>
 *   <li>失败请求也记录（result_status + error_msg）</li>
 * </ul>
 * <p>Lens 故事中可看到：请求线程事件 + async 线程的 INSERT admin_api_log，同一 traceId。</p>
 */
@Configuration
public class ApiLogConfig implements WebMvcConfigurer {

    private final SysMapper sysMapper;
    private final AsyncTaskExecutor taskExecutor;

    public ApiLogConfig(SysMapper sysMapper, @Qualifier("applicationTaskExecutor") AsyncTaskExecutor taskExecutor) {
        this.sysMapper = sysMapper;
        this.taskExecutor = taskExecutor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new ApiLogInterceptor()).addPathPatterns("/api/**");
    }

    class ApiLogInterceptor implements HandlerInterceptor {

        private static final String ATTR_START = "api-log-start";

        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            request.setAttribute(ATTR_START, System.nanoTime());
            return true;
        }

        @Override
        public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                     Object handler, Exception ex) {
            // 业务线程上捕获 traceId（此时 RuntimeTraceContext 仍绑定在请求线程）
            final String traceId = RuntimeTraceContext.currentTraceId();
            final String uri = request.getRequestURI();
            final String method = request.getMethod();
            final String params = request.getQueryString();
            final String clientIp = request.getRemoteAddr();
            final int status = response.getStatus();
            final String errorMsg = ex == null ? null
                    : String.valueOf(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getName());
            long startNanos = (Long) request.getAttribute(ATTR_START);
            final int costMs = (int) ((System.nanoTime() - startNanos) / 1_000_000);

            // 异步写日志：traceId 值已捕获，随闭包传入异步线程（PRD：日志异步化不阻塞主线程）
            taskExecutor.submit(() -> {
                try {
                    sysMapper.insertApiLog(traceId, uri, method, clientIp, params, status, errorMsg,
                            costMs, LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
                } catch (Exception ignored) {
                    // 日志失败不影响业务（PRD：失败隔离）
                }
            });
        }
    }
}
