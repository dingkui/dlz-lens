package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 调用栈帧 - 对应 StackTraceElement 的轻量序列化版本
 * 用于前端展示完整调用链路
 */
@Getter
@Setter
public class StackFrame implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 全限定类名 */
    private String className;
    /** 方法名 */
    private String methodName;
    /** 源文件名 e.g. OrderService.java */
    private String fileName;
    /** 源码绝对路径（供 IDE 跳转，消费线程填充） */
    private String filePath;
    /** 行号 */
    private int lineNumber;

    public StackFrame() {
    }

    public StackFrame(String className, String methodName, String fileName, int lineNumber) {
        this.className = className;
        this.methodName = methodName;
        this.fileName = fileName;
        this.lineNumber = lineNumber;
    }

    /**
     * 从 JDK StackTraceElement 转换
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

    // Getters & Setters

    @Override
    public String toString() {
        return className + "." + methodName + "(" + fileName + ":" + lineNumber + ")";
    }
}
