package com.dlz.lens.protocol;

import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.transport.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 协议模型 JSON 往返测试：验证协议在序列化/反序列化边界上的兼容性与安全性。
 *
 * <p>覆盖两类关键约定：</p>
 * <ul>
 *   <li>未知枚举值必须报错（禁止静默猜测为某个枚举值），保证协议演进时能尽早暴露不兼容；</li>
 *   <li>EventBatch 往返后，事件与完成记录之间的关联字段完整保留，且内部/敏感字段
 *       （如 nplusOneSuspected、slowSql、rawStackTrace）不会被序列化输出。</li>
 * </ul>
 */
class ProtocolRoundTripTest {
    /**
     * 验证反序列化未知的 {@link ExecuteType} 枚举值时会抛出
     * {@link com.fasterxml.jackson.databind.exc.InvalidFormatException}，而不是猜测/忽略。
     */
    @Test void unknownEventEnumIsRejectedRatherThanGuessed() {
        assertThrows(com.fasterxml.jackson.databind.exc.InvalidFormatException.class,()->
            new ObjectMapper().readValue("{\"type\":\"UNKNOWN_FRAMEWORK\"}",EventRecord.class));
    }

    /**
     * 验证事件记录与链路完成记录经 JSON 往返后，关联字段（transactionId、parentEventId、
     * droppedEventCount、batchSequence）保持不变，同时确认内部字段不会出现在线上报文中。
     */
    @Test void eventsAndCompletionPreserveCorrelationAcrossJsonBoundary() throws Exception {
        EventRecord fact=new EventRecord();fact.setType(ExecuteType.HTTP);fact.setStoryInstanceId("request");fact.setTraceId("distributed");fact.setParentEventId("parent");fact.setTransactionId("tx");fact.setCostMs(15);
        EventBatch envelope=new EventBatch();envelope.setBootId("boot");envelope.setInstanceId("instance");envelope.setBatchSequence(7);envelope.getEvents().add(fact);
        TraceCompletion completion=new TraceCompletion();completion.setStoryInstanceId("request");completion.setDroppedEventCount(2);envelope.getCompletions().add(completion);
        ObjectMapper mapper=new ObjectMapper();String wire=mapper.writeValueAsString(envelope);EventBatch restored=mapper.readValue(wire,EventBatch.class);
        assertEquals("tx",restored.getEvents().get(0).getTransactionId());assertEquals("parent",restored.getEvents().get(0).getParentEventId());
        assertEquals(2,restored.getCompletions().get(0).getDroppedEventCount());assertEquals(7,restored.getBatchSequence());
        assertFalse(wire.contains("nplusOneSuspected"));assertFalse(wire.contains("slowSql"));assertFalse(wire.contains("rawStackTrace"));
    }
}