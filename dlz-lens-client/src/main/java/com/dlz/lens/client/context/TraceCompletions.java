package com.dlz.lens.client.context;

import com.dlz.lens.protocol.transport.TraceCompletion;

public final class TraceCompletions {
    public static TraceCompletion from(
            RuntimeTraceContext context,
            int httpStatus,
            Throwable failure,
            String sanitizedUrl,
            String sanitizedMessage) {
        TraceCompletion completion = new TraceCompletion();
        completion.setTriggerType(context.getTriggerType());
        completion.setTraceId(context.getTraceId());
        completion.setStoryInstanceId(context.getStoryInstanceId());
        completion.setSegmentId(context.getSegmentId());
        completion.setRequestUrl(sanitizedUrl);
        completion.setRequestMethod(context.getRequestMethod());
        completion.setRouteTemplate(context.getRouteTemplate());
        completion.setEntryClassName(context.getEntryClassName());
        completion.setEntryMethodName(context.getEntryMethodName());
        completion.setStartTime(context.getStartTime());
        completion.setEndTime(System.currentTimeMillis());
        completion.setTotalCostMs(context.totalCostMs());
        completion.setHttpStatus(httpStatus);
        completion.setErrorType(failure == null ? null : failure.getClass().getSimpleName());
        completion.setErrorMessage(sanitizedMessage);
        if (failure == null && httpStatus >= 200 && httpStatus < 300 && context.getBusinessFailure() != null) {
            completion.setErrorType("BusinessFailure");
            completion.setErrorMessage(context.getBusinessFailure());
        }
        com.dlz.lens.client.context.StoryScenarioContext.writeCompletion(completion);
        return completion;
    }
}
