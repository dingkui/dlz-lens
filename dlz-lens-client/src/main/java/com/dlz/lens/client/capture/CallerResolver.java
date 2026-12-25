package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.CallerInfo;

/**
 * 调用方解析器：从线程栈帧中定位真正的业务调用代码行。
 *
 * <p>设计思路：</p>
 * <ul>
 *   <li>核心目标是“找到第一个业务帧”，即不在排除包、不在代理/动态类中的栈帧；</li>
 *   <li>不使用固定栈深度（代理层数随框架变化），而是依据“包含/排除包规则 + 动态代理类名特征”
 *       做证据驱动的选择，因此不同的代理/包装深度不会改变最终选中的业务帧；</li>
 *   <li>若配置了 {@code includePackages}，则只接受匹配这些前缀的类；否则只依赖排除列表和代理特征；</li>
 *   <li>找不到业务帧时返回 null，**不伪造**调用方，避免把框架内部帧当作业务起点误导排障。</li>
 * </ul>
 *
 * <p>用法：由 {@link ClientCaptureRuntime} 在创建记录时调用，解析结果写入 {@code CallerInfo}。</p>
 */
public class CallerResolver {

    /** 采集配置（包含/排除包、栈策略等） */
    private final CaptureConfig config;

    /**
     * 构造解析器。
     *
     * @param config 采集配置
     */
    public CallerResolver(CaptureConfig config) {
        this.config = config;
    }

    /**
     * 解析当前业务调用位置（从新捕获的线程栈开始）。
     *
     * @param realCallerStackDepth 旧版栈深度提示，仅为兼容保留；实际由证据规则决定调用方
     * @return 业务调用方信息；无法定位时返回 null
     */
    public CallerInfo resolve(int realCallerStackDepth) {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        return resolveFromStack(stack, realCallerStackDepth);
    }

    /**
     * 解析当前业务调用位置（自动选择栈帧）。
     */
    public CallerInfo resolve() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        return resolveFromStack(stack, 1);
    }

    /**
     * 从已有栈帧数组中解析业务调用位置。
     *
     * <p>从栈顶开始扫描，跳过排除包与动态代理类；如配置了包含包，还必须匹配其一。
     * 命中第一个符合条件的栈帧即返回其类名、方法名、文件名与行号。</p>
     *
     * @param stack   栈帧数组
     * @param skipCount 旧版深度提示，保留用于二进制兼容，不参与选择
     * @return 业务调用方；无匹配时返回 null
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
     * 判断类名是否属于业务代码（未被排除，且在配置了包含包时匹配包含包）。
     * 供 {@link ClientCaptureRuntime} 的栈过滤（compactStack）判断业务帧优先级。
     */
    boolean business(String name) {
        if (isExcluded(name)) return false;
        for (String pkg : config.getIncludePackages()) if (name.startsWith(pkg)) return true;
        return config.getIncludePackages().isEmpty();
    }

    /**
     * 判断类名是否在排除包列表内，或属于常见动态代理/生成类
     * （$$Lambda$、$$EnhancerBy、$$FastClassBy、$Proxy、CGLIB$$）。
     */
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