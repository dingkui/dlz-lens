package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 调用方信息：精确到代码行，标识某次操作是由哪段业务代码发起的。
 *
 * <p>用于问题定位时直接跳转到调用处（类、方法、文件名、行号、源码路径）。
 * {@link #simpleClassName} 由 {@link #className} 自动推导，无需手动设置。</p>
 */
@Getter
public class CallerInfo implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 全限定类名，例如 com.example.service.OrderService */
    private String className;
    /** 简单类名，例如 OrderService（由 className 自动计算） */
    private String simpleClassName;
    /** 方法名 */
    @Setter private String methodName;
    /** Java 源文件名，例如 OrderService.java */
    @Setter private String fileName;
    /** 源文件绝对路径（用于 IDE 跳转），例如 /path/to/OrderService.java */
    @Setter private String filePath;
    /** 源码行号 */
    @Setter private int lineNumber;
    /** 类加载器来源（用于辅助定位类来自哪个 jar/目录） */
    @Setter private String classLoader;

    /** 供 Jackson 反序列化使用的无参构造器 */
    public CallerInfo() {}

    /**
     * 便捷构造器：创建精确到行的调用方信息，并自动推导简单类名。
     *
     * @param className  全限定类名
     * @param methodName 方法名
     * @param fileName   源文件名
     * @param lineNumber 源码行号
     */
    public CallerInfo(String className, String methodName, String fileName, int lineNumber) {
        this.className = className;
        this.methodName = methodName;
        this.fileName = fileName;
        this.lineNumber = lineNumber;
        if (className != null && className.contains(".")) {
            this.simpleClassName = className.substring(className.lastIndexOf('.') + 1);
        } else {
            this.simpleClassName = className;
        }
    }

    /** 日志展示用的短格式：{@code OrderService.java:42} */
    public String toShortString() {
        return fileName + ":" + lineNumber;
    }

    /** 中等详细格式：{@code OrderService.create(OrderService.java:42)} */
    public String toMediumString() {
        return simpleClassName + "." + methodName + "(" + fileName + ":" + lineNumber + ")";
    }

    // Getters & Setters

    /**
     * 设置全限定类名，并同步推导简单类名（取最后一个 '.' 之后的部分）。
     */
    public void setClassName(String className) {
        this.className = className;
        if (className != null && className.contains(".")) {
            this.simpleClassName = className.substring(className.lastIndexOf('.') + 1);
        } else {
            this.simpleClassName = className;
        }
    }

    /** 默认输出中等详细格式，见 {@link #toMediumString()} */
    @Override
    public String toString() {
        return toMediumString();
    }
}