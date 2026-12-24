package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 调用方信息 - 精确到代码行
 */
@Getter
public class CallerInfo implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 全限定类名 e.g. com.example.service.OrderService */
    private String className;
    /** 简单类名 e.g. OrderService */
    private String simpleClassName;
    /** 方法名 */
    @Setter private String methodName;
    /** Java 源文件名 e.g. OrderService.java */
    @Setter private String fileName;
    /** 源文件绝对路径（用于 IDE 跳转）e.g. /path/to/OrderService.java */
    @Setter private String filePath;
    /** 行号 */
    @Setter private int lineNumber;
    /** 类加载器来源（用于辅助定位） */
    @Setter private String classLoader;

    public CallerInfo() {}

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

    /** 用于日志显示的短格式：OrderService.java:42 */
    public String toShortString() {
        return fileName + ":" + lineNumber;
    }

    /** 类名.方法(文件名:行号) 格式 */
    public String toMediumString() {
        return simpleClassName + "." + methodName + "(" + fileName + ":" + lineNumber + ")";
    }

    // Getters & Setters
    public void setClassName(String className) {
        this.className = className;
        if (className != null && className.contains(".")) {
            this.simpleClassName = className.substring(className.lastIndexOf('.') + 1);
        } else {
            this.simpleClassName = className;
        }
    }

    @Override
    public String toString() {
        return toMediumString();
    }
}
