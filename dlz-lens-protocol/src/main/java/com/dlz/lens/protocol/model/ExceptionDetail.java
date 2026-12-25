package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 异常详情：异常图（exception graph）中的一个有界节点。
 *
 * <p>用于把异常本身及其 cause 链、suppressed 异常展开成扁平的列表结构，
 * 每个节点通过 {@link #relation} 和 {@link #parentIndex} 描述与父节点的关系，
 * 从而在序列化/前端展示时还原异常层级。节点数量与堆栈深度会被截断，避免上报数据过大。</p>
 */
@Getter
@Setter
public class ExceptionDetail implements Serializable {
    private static final long serialVersionUID = 1L;
    /** 异常类全限定名 */
    private String type;
    /** 异常消息（超长会被截断） */
    private String message;
    /** 与父异常的关系：root（根异常）/ cause（起因）/ suppressed（被压制异常） */
    private String relation;
    /** 父节点在列表中的下标，-1 表示根节点 */
    private int parentIndex = -1;
    /** 该异常的堆栈帧列表（有上限） */
    private List<StackFrame> stack = new ArrayList<>();
    /** 该节点的消息或堆栈是否发生过截断 */
    private boolean truncated;

}