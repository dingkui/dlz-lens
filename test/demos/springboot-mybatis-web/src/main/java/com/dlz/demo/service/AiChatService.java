package com.dlz.demo.service;

import com.dlz.demo.mapper.SysMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 模拟 dlz-admin PRD A.7 的 AI 对话：
 * <ul>
 *   <li>A.7.1 SSE 流式输出（逐 token，非一次性返回）</li>
 *   <li>A.7.2 异步保存对话历史（PRD：Spring Event 异步，此处用线程池）+ REQUIRES_NEW 独立事务</li>
 *   <li>跨线程 Trace：Boot 默认线程池经 lens TraceTaskDecorator 自动传播 traceId，
 *       Lens 故事中 async 线程的 INSERT 与请求线程的事件归属同一 traceId</li>
 * </ul>
 */
@Service
public class AiChatService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SysMapper sysMapper;
    private final AsyncTaskExecutor taskExecutor;

    public AiChatService(SysMapper sysMapper, @Qualifier("applicationTaskExecutor") AsyncTaskExecutor taskExecutor) {
        this.sysMapper = sysMapper;
        this.taskExecutor = taskExecutor;
    }

    /**
     * 流式回答（模拟 AI 逐 token 输出）：分片发送，每片间隔 80ms。
     * <p>返回分片列表由 Controller 逐个经 SseEmitter 发送。</p>
     */
    public List<String> streamAnswer(String question) {
        String answer = "关于「" + question + "」的建议：1) 使用 dlz-lens 记录每一次 SQL 与事务边界；"
                + "2) 关注 N+1 与大事务诊断信号；3) 打开独立 Admin 查看完整请求故事。";
        List<String> chunks = new java.util.ArrayList<>();
        int step = 8;
        for (int i = 0; i < answer.length(); i += step) {
            chunks.add(answer.substring(i, Math.min(answer.length(), i + step)));
        }
        return chunks;
    }

    /**
     * 异步保存对话历史（PRD A.7.2：异步保存 + 失败重试）：
     * <p>提交到 Boot 默认线程池（lens TraceTaskDecorator 自动传播 traceId），
     * 用户提问与 AI 回答各 INSERT 一条，首写失败自动重试一次（token 计数入库）。</p>
     */
    public void saveHistoryAsync(String sessionId, String question, String answer, int tokens) {
        taskExecutor.submit(() -> {
            // 模拟 PRD A.7.2 的保存重试：首次失败，重试成功
            boolean saved = false;
            int attempts = 0;
            while (!saved && attempts < 2) {
                attempts++;
                try {
                    if (attempts == 1) {
                        throw new IllegalStateException("模拟对话保存失败（第 1 次尝试），将重试");
                    }
                    doSave(sessionId, question, answer, tokens);
                    saved = true;
                } catch (Exception ignored) {
                    // 重试
                }
            }
        });
    }

    /** 异步线程上执行的两条 INSERT（自动提交，无显式事务）。 */
    private void doSave(String sessionId, String question, String answer, int tokens) {
        String now = LocalDateTime.now().format(TS);
        sysMapper.insertChatHistory(sessionId, "user", question, question.length(), now);
        sysMapper.insertChatHistory(sessionId, "assistant", answer, tokens, now);
    }

    /** 对话历史查询（PRD A.7.1：历史消息顺序正确 旧→新）。 */
    public List<Map<String, Object>> history(String sessionId) {
        return sysMapper.listChatHistory(sessionId);
    }

    public static String newSessionId() {
        return "chat-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
