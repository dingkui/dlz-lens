package com.dlz.demo.controller;

import com.dlz.demo.service.AiChatService;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/**
 * 模拟 dlz-admin PRD A.7 的 AI 对话（SSE 流式 + 异步保存历史）。
 * <p>示例：GET /api/ai/chat?q=怎么排查慢SQL&sessionId=demo-session</p>
 */
@RestController
@RequestMapping("/api/ai")
public class AiChatController {

    private static final long SSE_TIMEOUT_MS = 30_000L;

    private final AiChatService aiChatService;

    public AiChatController(AiChatService aiChatService) {
        this.aiChatService = aiChatService;
    }

    /**
     * A.7.1 SSE 流式对话：
     * <ol>
     *   <li>分片生成回答（模拟逐 token）</li>
     *   <li>SseEmitter 逐片推送（每片间隔 80ms，真实流式节奏）</li>
     *   <li>完成后异步保存问答历史（跨线程 Trace：async 线程的 INSERT 与请求事件同 traceId）</li>
     * </ol>
     * <p>SSE 的 worker 线程是自定义线程，不在 Boot 线程池（lens TraceTaskDecorator）覆盖范围内，
     * 因此在请求线程上捕获 TraceSnapshot、worker 内手动 replay —— 即 PRD A.4.1
     * "trace_id 在请求-异步任务间正确传递"的手动传播演示。</p>
     */
    @GetMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@RequestParam String q,
                           @RequestParam(required = false) String sessionId) {
        final String session = sessionId == null || sessionId.isEmpty()
                ? AiChatService.newSessionId() : sessionId;
        List<String> chunks = aiChatService.streamAnswer(q);
        StringBuilder fullAnswer = new StringBuilder();

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        Thread worker = new Thread(RuntimeTraceContext.wrap(() -> {
            try {
                for (String chunk : chunks) {
                    fullAnswer.append(chunk);
                    emitter.send(SseEmitter.event()
                            .name("message")
                            .data(chunk));
                    Thread.sleep(80);
                }
                emitter.send(SseEmitter.event().name("done").data(session));
                emitter.complete();
            } catch (Exception e) {
                // 客户端提前断开时进入这里：对话内容已经产生，仍然保存（PRD：历史不丢）
                emitter.completeWithError(e);
            } finally {
                // A.7.2 异步保存对话历史：此刻 worker 线程已持有 Trace 上下文，
                // taskExecutor.submit 时 lens 装饰器会再次捕获并向 async 线程传播同一 traceId
                aiChatService.saveHistoryAsync(session, q, fullAnswer.toString(),
                        fullAnswer.length() / 2);
            }
        }), "ai-sse-demo");
        worker.setDaemon(true);
        worker.start();
        return emitter;
    }

    /** A.7.1 历史消息查询（旧→新排序）：GET /api/ai/history?sessionId=demo-session */
    @GetMapping("/history")
    public List<Map<String, Object>> history(@RequestParam String sessionId) {
        return aiChatService.history(sessionId);
    }
}
