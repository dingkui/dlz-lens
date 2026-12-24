package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.CallerInfo;

/**
 * 调用方解析器 - 从当前线程栈帧中定位业务代码
 * 核心护城河之一：跳过框架类、代理类，精准定位到业务代码行
 */
public class CallerResolver {

    private final CaptureConfig config;

    public CallerResolver(CaptureConfig config) {
        this.config = config;
    }

    /**
     * 解析当前业务调用位置
     * @param realCallerStackDepth legacy hint; package evidence, not a magic depth, decides the caller
     */
    public CallerInfo resolve(int realCallerStackDepth) {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        return resolveFromStack(stack, realCallerStackDepth);
    }

    /**
     * 解析当前业务调用位置（自动计算栈深度）
     */
    public CallerInfo resolve() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        return resolveFromStack(stack, 1);
    }

    /**
     * 从已有的栈帧数组中解析业务调用位置
     * @param stack 栈帧数组
     * @param skipCount legacy hint retained for binary compatibility
     */
    public CallerInfo resolveFromStack(StackTraceElement[] stack, int skipCount) {
        if (stack == null || stack.length == 0) {
            return null;
        }

        // Scan from the capture boundary. Internal/framework frames are rejected by evidence rules,
        // so different proxy depths cannot change the selected business frame.
        int startIndex = 0;

        for (int i = startIndex; i < stack.length; i++) {
            StackTraceElement element = stack[i];
            String className = element.getClassName();

            // 跳过排除的包
            if (isExcluded(className)) {
                continue;
            }

            // 如果配置了 include 包，必须匹配
            if (!config.getIncludePackages().isEmpty()) {
                boolean included = false;
                for (String pkg : config.getIncludePackages()) {
                    if (className.startsWith(pkg)) {
                        included = true;
                        break;
                    }
                }
                if (!included) {
                    continue;
                }
            }

            // 找到第一个业务类
            return new CallerInfo(
                    className,
                    element.getMethodName(),
                    element.getFileName(),
                    element.getLineNumber()
            );
        }

        // Do not fabricate a business caller from an unknown framework frame.
        return null;
    }

    /**
     * 判断类名是否在排除列表中
     */
    boolean business(String name) {
        if (isExcluded(name)) return false;
        for (String pkg : config.getIncludePackages()) if (name.startsWith(pkg)) return true;
        return config.getIncludePackages().isEmpty();
    }

    private boolean isExcluded(String className) {
        for (String pkg : config.getExcludePackages()) {
            if (className.startsWith(pkg)) {
                return true;
            }
        }
        // 动态代理类
        if (className.contains("$$Lambda$")
                || className.contains("$$EnhancerBy")
                || className.contains("$$FastClassBy")
                || className.contains("$Proxy")
                || className.contains("CGLIB$$")) {
            return true;
        }
        return false;
    }
}
