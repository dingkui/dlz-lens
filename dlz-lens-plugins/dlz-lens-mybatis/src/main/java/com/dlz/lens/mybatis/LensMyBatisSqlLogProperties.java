package com.dlz.lens.mybatis;

import lombok.Getter;
import lombok.Setter;

/**
 * 可选独立 MyBatis SQL 日志记录器的配置。
 *
 * <p>用于控制 {@link LensMyBatisSqlLogInterceptor} 的行为：</p>
 * <ul>
 *   <li>{@link #enabled}：是否启用日志输出；</li>
 *   <li>{@link #showCaller}：是否输出业务调用位置；</li>
 *   <li>{@link #showMapper}：是否输出 Mapper statement id；</li>
 *   <li>{@link #sqlDisplayMode}：SQL 展示模式，{@code TEMPLATE} 保留 ? 并附加 params，
 *       {@code EXECUTABLE} 安全回填参数值；未知值统一回退为 EXECUTABLE；</li>
 *   <li>{@link #loggerName}：输出到的 logger 名称，默认 {@code dlz-sql}，便于独立控制日志级别。</li>
 * </ul>
 */
@Getter
public class LensMyBatisSqlLogProperties {
    /** 是否启用日志，默认启用 */
    @Setter private boolean enabled = true;
    /** 是否显示调用方位置，默认开启 */
    @Setter private boolean showCaller = true;
    /** 是否显示 Mapper statement id，默认开启 */
    @Setter private boolean showMapper = true;
    /** TEMPLATE 保留 '?' 并附加 params 后缀；EXECUTABLE 安全回填格式化后的参数值 */
    private String sqlDisplayMode = "EXECUTABLE";
    /** 日志输出的 logger 名称，默认 dlz-sql */
    @Setter private String loggerName = "dlz-sql";

    /**
     * 设置 SQL 展示模式：仅识别 TEMPLATE（忽略大小写），其他任何值都归一化为 EXECUTABLE。
     */
    public void setSqlDisplayMode(String sqlDisplayMode) {
        this.sqlDisplayMode = "TEMPLATE".equalsIgnoreCase(sqlDisplayMode) ? "TEMPLATE" : "EXECUTABLE";
    }
}