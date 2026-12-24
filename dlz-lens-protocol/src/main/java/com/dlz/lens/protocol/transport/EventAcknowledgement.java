package com.dlz.lens.protocol.transport;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/** Server response for one agent batch. */
@Getter
@Setter
public class EventAcknowledgement implements Serializable {
    private static final long serialVersionUID = 1L;
    private String bootId;
    private boolean durable;
    private long batchSequence;
    private int acceptedCount;
    private int duplicateCount;
    private int rejectedCount;
    private long serverTime = System.currentTimeMillis();
    private long retryAfterMs;

}
