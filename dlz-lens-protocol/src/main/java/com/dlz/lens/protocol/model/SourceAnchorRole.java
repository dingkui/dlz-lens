package com.dlz.lens.protocol.model;

/**
 * 源码锚点语义角色枚举。
 *
 * <p>描述一个源码位置在运行时事件中扮演的语义角色，用于在多个候选调用点中
 * 选取最符合业务语义的位置（例如区分“业务发起方”与“框架内部实现”）。</p>
 *
 * <p>用法：设置到 {@link SourceAnchor#setRole(SourceAnchorRole)}，
 * 并可通过 {@link SourceAnchorSet#best(SourceAnchorRole)} 按角色挑选置信度最高的锚点。</p>
 */
public enum SourceAnchorRole {
    /** 业务逻辑起点：真正触发该操作的用户业务代码位置 */
    BUSINESS_ORIGIN,
    /** 直接调用方：紧邻该 IO 操作的上层调用位置 */
    DIRECT_CALLER,
    /** 框架归属方：由框架/中间件自身代码持有的位置（通常用于过滤噪声） */
    FRAMEWORK_OWNER,
    /** 定义位置：如 Mapper 接口方法、XML statement 的定义处 */
    DEFINITION_SITE,
    /** 执行位置：该操作实际被执行的代码位置 */
    EXECUTION_SITE
}