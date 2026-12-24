package com.dlz.lens.protocol.model;

/** Origin of one execution. Individual outbound IO events have their own ExecuteType. */
public enum TriggerType {
    HTTP, SCHEDULED, MESSAGE, QUEUE, EVENT, MANUAL
}
