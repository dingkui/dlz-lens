package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 调用栈帧：JDK {@link StackTraceElement} 的轻量可序列化版本。
 *
 * <p>用于在前端展示完整调用链路，或作为异常堆栈结构上报。
 * 相比 StackTraceElement 多了 {@link #filePath} 字段，可由消费线程补充绝对路径以支持 IDE 跳转。</p>
 */
@Getter
@Setter
public class StackFrame implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 全限定类名 */
    private String className;
    /** 方法名 */
    private String methodName;
    /** 源文件名，例如 OrderService.java */
    private String fileName;
    /** 源码绝对路径（供 IDE 跳转，通常由消费线程填充） */
    private String filePath;
    /** 源码行号 */
    private int lineNumber;

    /** 供 Jackson 反序列化使用的无参构造器 */
    public StackFrame() {
    }

    /**
     * 便捷构造器：直接指定栈帧字段。
     *
     * @param className  全限定类名
     * @param methodName 方法名
     * @param fileName   源文件名
     * @param lineNumber 行号
     */
    public StackFrame(String className, String methodName, String fileName, int lineNumber) {
        this.className = className;
        this.methodName = methodName;
        this.fileName = fileName;
        this.lineNumber = lineNumber;
    }

    /**
     * 从 JDK {@link StackTraceElement} 转换生成栈帧对象。
     *
     * @param element 原始栈帧元素，可为 null
     * @return 转换后的 StackFrame；入参为 null 时返回 null
     */
    public static StackFrame fromStackTraceElement(StackTraceElement element) {
        if (element == null) {
            return null;
        }
        return new StackFrame(
                element.getClassName(),
                element.getMethodName(),
                element.getFileName(),
                element.getLineNumber()
        );
    }

    // Getters & Setters（由 Lombok 生成）

    /** 输出形如 {@code com.example.OrderService.create(OrderService.java:42)} 的字符串 */
    @Override
    public String toString() {
        return className + "." + methodName + "(" + fileName + ":" + lineNumber + ")";
    }
}