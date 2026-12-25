package com.dlz.lens.starter.task;

import com.dlz.lens.client.capture.CaptureSuppression;
import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.model.ExecuteType;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;

/**
 * 业务方法观测 AOP 顾问（由 {@code dlz.lens.method.includes} 显式开启）：按“完整类名.方法名（或方法名 *）”精确白名单为业务方法记录 METHOD 事件。
 *
 * <p>设计要点：</p>
 * <ul>
 * <li>规则只允许精确类名（拒绝 Lens/Spring 自身包），仅方法名支持通配符 *；</li>
 * <li>排除 final/static/合成/桥接/Object 方法、Future/CompletionStage/Reactor/响应式返回类型与 {@code @Async} 方法；</li>
 * <li>调用时创建 {@code BUSINESS_METHOD} 记录并设置/恢复 {@code methodEventId}，业务异常仍原样抛出；采集故障只忽略；</li>
 * <li>顺序低于任务顾问，保证定时方法先由任务顾问建立故事。</li>
 * </ul>
 */
public final class BusinessMethodAdvisor extends StaticMethodMatcherPointcutAdvisor {
    private static final String ASYNC = "org.springframework.scheduling.annotation.Async";
    private final Map<String, Set<String>> methods = new HashMap<>();
    private final ObjectProvider<ClientCaptureRuntime> provider;

    public BusinessMethodAdvisor(ObjectProvider<ClientCaptureRuntime> provider, String[] includes) {
        this.provider = provider;
        for (String rule : includes) {
            if (rule == null) continue;
            rule = rule.trim();
            int split = rule.lastIndexOf('.');
            if (split <= 0 || split == rule.length() - 1) continue;
            String owner = rule.substring(0, split);
            if (owner.startsWith("com.dlz.lens.") || owner.startsWith("org.springframework.")) continue;
            methods.computeIfAbsent(owner, k -> new HashSet<>()).add(rule.substring(split + 1));
        }
        // A scheduled method can also be observed. The task advisor must open the execution first.
        setOrder(Ordered.HIGHEST_PRECEDENCE + 200);
        setClassFilter(type -> methods.containsKey(type.getName()) && !Modifier.isFinal(type.getModifiers()));
        setAdvice((MethodInterceptor) this::observe);
    }

    @Override
    public boolean matches(Method candidate, Class<?> target) {
        Set<String> names = methods.get(target.getName());
        if (names == null || !(names.contains("*") || names.contains(candidate.getName()))) return false;
        Method method = AopUtils.getMostSpecificMethod(candidate, target);
        int flags = method.getModifiers();
        Class<?> result = method.getReturnType();
        return Modifier.isPublic(flags) && !Modifier.isFinal(flags) && !Modifier.isStatic(flags)
                && !method.isSynthetic() && !method.isBridge() && method.getDeclaringClass() != Object.class
                && !AopUtils.isToStringMethod(method) && !AopUtils.isEqualsMethod(method) && !AopUtils.isHashCodeMethod(method)
                && !Future.class.isAssignableFrom(result) && !CompletionStage.class.isAssignableFrom(result)
                && !result.getName().startsWith("reactor.core.") && !result.getName().startsWith("org.reactivestreams.")
                && !AnnotatedElementUtils.isAnnotated(method, ASYNC) && !AnnotatedElementUtils.isAnnotated(target, ASYNC);
    }

    private Object observe(MethodInvocation invocation) throws Throwable {
        RuntimeTraceContext context = RuntimeTraceContext.get();
        if (context == null || CaptureSuppression.isSuppressed()) return invocation.proceed();
        ClientCaptureRuntime runtime;
        CaptureRecord record;
        try {
            runtime = provider.getIfAvailable();
            record = runtime == null || !runtime.isStarted() ? null : runtime.newRecord(ExecuteType.METHOD,
                    ClassUtils.getUserClass(invocation.getThis()).getName() + "." + invocation.getMethod().getName(), 2);
        } catch (RuntimeException | LinkageError unavailable) {
            record = null;
            runtime = null;
        }
        if (record == null) return invocation.proceed();
        String previous = context.getMethodEventId();
        context.setMethodEventId(record.getId());
        Throwable failure = null;
        long start = System.nanoTime();
        try {
            return invocation.proceed();
        } catch (Throwable error) {
            failure = error;
            throw error;
        } finally {
            context.setMethodEventId(previous);
            try {
                record.setOperationType("BUSINESS_METHOD");
                if (failure != null) record.setErrorType(failure.getClass().getName());
                runtime.finish(record, start, failure == null, null);
            } catch (RuntimeException | LinkageError ignored) {
                // Collection failure must not change the business result or exception.
            }
        }
    }
}
