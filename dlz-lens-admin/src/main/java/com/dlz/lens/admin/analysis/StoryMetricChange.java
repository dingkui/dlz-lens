package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/** Explainable count/duration metric change between two build revisions. */
@Getter
@Setter
public class StoryMetricChange implements Serializable {
    private static final long serialVersionUID = 1L;
    private String metric;
    private double beforeValue;
    private double afterValue;
    private double changeRatio;

}
