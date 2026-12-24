package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * MyBatis Mapper 位置信息 - 同时包含接口方法和 XML 位置
 */
@Getter
@Setter
public class MapperLocation implements Serializable {
    private static final long serialVersionUID = 1L;

    /** Mapper 接口类 */
    private String mapperInterface;
    /** Mapper 方法名 */
    private String mapperMethod;
    /** Reflection descriptor/toGenericString when available. */
    private String mapperMethodDescriptor;
    /** Mapper 接口 Java 文件名 */
    private String mapperFileName;
    /** Mapper 接口行号 */
    private int mapperLineNumber;
    /** MyBatis XML 资源路径 e.g. com/example/mapper/OrderMapper.xml */
    private String xmlResource;
    /** XML 文件中的行号 */
    private int xmlLineNumber;
    /** SQL ID (namespace.id) */
    private String statementId;
    /** XML / ANNOTATION / PROVIDER / UNKNOWN. */
    private String definitionKind;
    private String providerClass;
    private String providerMethod;

    public MapperLocation() {}

    public MapperLocation(String statementId) {
        this.statementId = statementId;
    }

    /** 是否定位到了 XML */
    public boolean hasXmlLocation() {
        return xmlResource != null && xmlLineNumber > 0;
    }

    /** 是否定位到了 Java 接口 */
    public boolean hasJavaLocation() {
        return mapperInterface != null && mapperLineNumber > 0;
    }

    // Getters & Setters
}
