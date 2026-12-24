package com.dlz.lens.starter.task;

import com.dlz.lens.client.capture.LensTasks;
import com.dlz.lens.protocol.model.TriggerType;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Uses the application's existing Spring proxy infrastructure. No broker dependencies. */
public final class BackgroundTaskAdvisor extends StaticMethodMatcherPointcutAdvisor {
    private static final String ASYNC = "org.springframework.scheduling.annotation.Async";

    public BackgroundTaskAdvisor(ObjectProvider<LensTasks> provider) {
        setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        setClassFilter(type -> !Modifier.isFinal(type.getModifiers())
                && !type.getName().startsWith("org.springframework.")
                && !type.getName().startsWith("com.dlz.lens.starter.config."));
        setAdvice((MethodInterceptor) invocation -> {
            LensTasks tasks;
            try {
                tasks = provider.getIfAvailable();
            } catch (RuntimeException unavailable) {
                tasks = null;
            }
            if (tasks == null || invocation.getThis() == null) return invocation.proceed();
            Class<?> owner = ClassUtils.getUserClass(invocation.getThis());
            Method method = AopUtils.getMostSpecificMethod(invocation.getMethod(), owner);
            return tasks.call(trigger(method), owner.getName() + "." + method.getName(),
                    null, invocation::proceed);
        });
    }

    private final java.util.Map<String,TriggerType> discovered=new java.util.concurrent.ConcurrentHashMap<>();
    public java.util.Map<String,TriggerType> discoveredTasks() {
        return new java.util.TreeMap<>(discovered);
    }

    @Override
    public boolean matches(Method candidate, Class<?> target) {
        Method method = AopUtils.getMostSpecificMethod(candidate, target);
        int flags = method.getModifiers();
        // Futures, reactive publishers and asynchronous methods have a different completion boundary.
        boolean matched = method.getReturnType() == void.class && Modifier.isPublic(flags)
                && !Modifier.isStatic(flags) && !Modifier.isFinal(flags) && trigger(method) != null
                && !AnnotatedElementUtils.isAnnotated(method, ASYNC)
                && !AnnotatedElementUtils.isAnnotated(target, ASYNC);
        if (matched && discovered.size()<2000)
            discovered.putIfAbsent(ClassUtils.getUserClass(target).getName()+"."+method.getName(),trigger(method));
        return matched;
    }

    private static TriggerType trigger(Method method) {
        if (AnnotatedElementUtils.isAnnotated(method, "org.springframework.scheduling.annotation.Scheduled")
                || AnnotatedElementUtils.isAnnotated(method, "org.springframework.scheduling.annotation.Schedules"))
            return TriggerType.SCHEDULED;
        if (AnnotatedElementUtils.isAnnotated(method, "org.springframework.kafka.annotation.KafkaListener")
                || AnnotatedElementUtils.isAnnotated(method, "org.springframework.amqp.rabbit.annotation.RabbitListener"))
            return TriggerType.MESSAGE;
        if (AnnotatedElementUtils.isAnnotated(method, "org.springframework.context.event.EventListener"))
            return TriggerType.EVENT;
        return null;
    }
}
