package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 指标变化项：记录指标名、前后值与变化比率，属于 StoryChange 的组成部分（如耗时、错误率、SQL 数等）。
 */
@Getter
@Setter
public class StoryMetricChange implements Serializable {
    private static final long serialVersionUID = 1L;
    private String metric;
    private double beforeValue;
    private double afterValue;
    private double changeRatio;

}
