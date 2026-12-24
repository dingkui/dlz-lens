package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** A bounded node in an exception graph, including causes and suppressed failures. */
@Getter
@Setter
public class ExceptionDetail implements Serializable {
    private static final long serialVersionUID = 1L;
    private String type;
    private String message;
    private String relation;
    private int parentIndex = -1;
    private List<StackFrame> stack = new ArrayList<>();
    private boolean truncated;

}
