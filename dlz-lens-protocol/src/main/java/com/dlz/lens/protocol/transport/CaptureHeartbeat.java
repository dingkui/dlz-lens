package com.dlz.lens.protocol.transport;

import lombok.Getter;
import lombok.Setter;

/** Optional control channel. Never extend the strict event acknowledgement with policy fields. */
@Getter @Setter
public class CaptureHeartbeat {
    private String appName,instanceId,bootId,buildId,buildVersion;
    private String level,baseLevel;
    private long appliedRevision,fullUntil;
    private boolean pushParameters,parametersAllowed;
    private String rejectionReason;

    @Getter @Setter
    public static class Reply {
        private String level;
        private long serverTime,desiredRevision,fullUntil,slowRequestMs;
        private boolean pushParameters;
    }
}
