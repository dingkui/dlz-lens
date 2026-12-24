package com.dlz.lens.protocol;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.transport.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ProtocolRoundTripTest {
    @Test void unknownEventEnumIsRejectedRatherThanGuessed() {
        assertThrows(com.fasterxml.jackson.databind.exc.InvalidFormatException.class,()->
            new ObjectMapper().readValue("{\"type\":\"UNKNOWN_FRAMEWORK\"}",EventRecord.class));
    }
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
