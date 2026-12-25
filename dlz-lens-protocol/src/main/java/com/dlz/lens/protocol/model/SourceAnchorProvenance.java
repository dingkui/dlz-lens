package com.dlz.lens.protocol.model;

/**
 * 源码锚点来源枚举。
 *
 * <p>用于标识某个 {@link SourceAnchor}（源码位置证据）是通过什么途径发现的，
 * 便于消费端判断证据可信度与来源可靠性。例如：来自异常堆栈的位置比启发式推测的位置更可信。</p>
 *
 * <p>用法：在构造 {@link SourceAnchor} 时通过 {@code setProvenance(...)} 设置，
 * 序列化后随事件一起上报。</p>
 */
public enum SourceAnchorProvenance {
    /** 来自异常堆栈（StackTrace），证据最直接 */
    STACK_TRACE,
    /** 来自请求处理器（如 Controller 方法） */
    REQUEST_HANDLER,
    /** 来自 MyBatis 映射语句（Mapper 接口或 XML） */
    MYBATIS_STATEMENT,
    /** 来自 Feign 声明式 HTTP 客户端元数据 */
    FEIGN_METADATA,
    /** 来自日志事件（通过日志模板中的调用点推断） */
    LOGGING_EVENT,
    /** 来自源码资源索引（对项目源码文件进行检索匹配） */
    RESOURCE_INDEX,
    /** 启发式推断（如命名约定、方法名匹配），可靠性最低 */
    HEURISTIC
}