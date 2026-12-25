package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * MyBatis Mapper 位置信息：同时包含 Java 接口方法和 XML 映射文件两处位置。
 *
 * <p>用于把一次 SQL 操作精确关联到 Mapper 接口方法与 XML 中的具体语句行，
 * 便于在使用端直接跳转到定义处。</p>
 */
@Getter
@Setter
public class MapperLocation implements Serializable {
    private static final long serialVersionUID = 1L;

    /** Mapper 接口全限定类名 */
    private String mapperInterface;
    /** Mapper 接口中的方法名 */
    private String mapperMethod;
    /** 方法的反射描述符/完整签名（toGenericString），可用时填充 */
    private String mapperMethodDescriptor;
    /** Mapper 接口对应的 Java 源文件名 */
    private String mapperFileName;
    /** Mapper 接口方法在源码中的行号 */
    private int mapperLineNumber;
    /** MyBatis XML 资源路径，例如 com/example/mapper/OrderMapper.xml */
    private String xmlResource;
    /** XML 文件中的行号 */
    private int xmlLineNumber;
    /** SQL 语句 ID（namespace.id 形式） */
    private String statementId;
    /** 语句定义方式：XML / ANNOTATION / PROVIDER / UNKNOWN */
    private String definitionKind;
    /** 使用 Provider 方式时的 Provider 类名 */
    private String providerClass;
    /** 使用 Provider 方式时的 Provider 方法名 */
    private String providerMethod;

    /** 供 Jackson 反序列化使用的无参构造器 */
    public MapperLocation() {}

    /**
     * 便捷构造器：仅通过语句 ID 创建。
     *
     * @param statementId SQL 语句 ID（namespace.id）
     */
    public MapperLocation(String statementId) {
        this.statementId = statementId;
    }

    /** 是否已定位到 XML 中的具体位置（资源路径非空且行号大于 0） */
    public boolean hasXmlLocation() {
        return xmlResource != null && xmlLineNumber > 0;
    }

    /** 是否已定位到 Java 接口中的具体位置（接口名非空且行号大于 0） */
    public boolean hasJavaLocation() {
        return mapperInterface != null && mapperLineNumber > 0;
    }

    // Getters & Setters（由 Lombok 生成）
}