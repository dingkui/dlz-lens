package com.dlz.lens.client.context;

import com.dlz.lens.protocol.transport.TraceCompletion;

/**
 * 链路完成事实工厂：从 {@link RuntimeTraceContext} 与处理结果组装 {@link TraceCompletion}。
 *
 * <p>组装内容：触发类型、trace/story/segment、脱敏后的请求 URL 与方法/路由/入口、
 * 起止时间、总耗时、HTTP 状态码、错误类型与脱敏消息、场景标签。</p>
 *
 * <p>错误语义：有框架/系统异常时记录其简单类名与脱敏消息；若 HTTP 2xx 且存在业务失败标记
 * （{@code context.businessFailure}），则记录 errorType=BusinessFailure 与业务失败消息，
 * 使“返回 200 但业务失败”也能被识别。</p>
 */
public final class TraceCompletions {
    /**
     * 从上下文与结果创建完成事实。
     *
     * @param context          请求追踪上下文
     * @param httpStatus       HTTP 状态码（非 HTTP 场景为 0）
     * @param failure          框架/系统异常，可为 null
     * @param sanitizedUrl     已脱敏的请求 URL
     * @param sanitizedMessage 已脱敏的异常消息
     * @return 完成事实
     */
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