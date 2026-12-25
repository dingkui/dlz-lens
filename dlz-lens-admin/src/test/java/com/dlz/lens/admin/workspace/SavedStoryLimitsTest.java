package com.dlz.lens.admin.workspace;

import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.model.ExceptionDetail;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.StackFrame;
import com.dlz.lens.admin.model.RequestTrace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 保存故事限制测试：验证导入请求的异常图有界并脱敏、null 或畸形导入栈帧不会破坏重开证据、保存保留超出异常消息上限的安全 SQL 与 URL。
 */
class SavedStoryLimitsTest {
    @TempDir Path directory;

    @Test
    void importedRequestExceptionGraphIsBoundedAndRedacted() throws Exception {
        RequestTrace trace = trace();
        List<ExceptionDetail> nodes = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            ExceptionDetail node = new ExceptionDetail();
            node.setType("java.io.IOException");
            node.setMessage("Authorization: Bearer cause-secret");
            node.setRelation(i == 0 ? "root" : "cause");
            node.setParentIndex(i - 1);
            for (int frame = 0; frame < 80; frame++) {
                node.getStack().add(new StackFrame("sample.OrderService", "load", "OrderService.java", frame + 1));
            }
            nodes.add(node);
        }
        trace.setRequestExceptionDetails(nodes);
        SavedStoryStore store = new SavedStoryStore(directory);
        SavedStory incoming = new SavedStory(); incoming.setInstance(trace);
        SavedStory saved = store.importJson(new ObjectMapper().writeValueAsBytes(incoming));
        RequestTrace reopened = new SavedStoryStore(directory).read(saved.getSavedId()).getInstance();
        assertEquals(8, reopened.getRequestExceptionDetails().size());
        assertTrue(reopened.isRequestExceptionTruncated());
        for (int i = 0; i < 8; i++) {
            ExceptionDetail node = reopened.getRequestExceptionDetails().get(i);
            assertEquals(40, node.getStack().size());
            assertTrue(node.isTruncated());
            assertEquals(i - 1, node.getParentIndex());
            assertFalse(node.getMessage().contains("cause-secret"));
        }
        assertFalse(new String(store.exportJson(saved), StandardCharsets.UTF_8).contains("cause-secret"));
    }

    @Test
    void nullOrMalformedImportedFramesDoNotBreakReopenedEvidence() throws Exception {
        RequestTrace trace = trace();
        ExceptionDetail node = new ExceptionDetail();
        node.setType("java.io.IOException"); node.setRelation("root");
        StackFrame malformed = new StackFrame(repeat("c", 600), "token=frame-secret", "OrderService.java", Integer.MIN_VALUE);
        malformed.setFilePath("D:/" + repeat("p", 2500));
        node.setStack(Arrays.asList(null, malformed));
        trace.setRequestExceptionDetails(Arrays.asList(node));
        SavedStoryStore store = new SavedStoryStore(directory);
        SavedStory incoming = new SavedStory(); incoming.setInstance(trace);
        SavedStory saved = store.importJson(new ObjectMapper().writeValueAsBytes(incoming));
        ExceptionDetail clean = store.read(saved.getSavedId()).getInstance().getRequestExceptionDetails().get(0);
        assertTrue(clean.isTruncated());
        assertEquals(1, clean.getStack().size());
        StackFrame frame = clean.getStack().get(0);
        assertEquals(-1, frame.getLineNumber());
        assertTrue(frame.getClassName().length() <= 259);
        assertTrue(frame.getFilePath().length() <= 2003);
        assertFalse(frame.getMethodName().contains("frame-secret"));
    }

    @Test
    void savingPreservesSafeSqlAndUrlBeyondTheExceptionMessageLimit() throws Exception {
        RequestTrace trace = trace();
        StringBuilder sql = new StringBuilder("select ");
        for (int i = 0; i < 140; i++) sql.append("field_").append(i).append(", ");
        sql.append("terminal_marker from accounts");
        SqlRecord record = new SqlRecord(); record.setType(ExecuteType.SELECT); record.setOperationType("SELECT");
        record.setSql(sql.toString()); trace.addRecord(record);
        trace.setRequestUrl("/orders/" + repeat("p", 1300) + "/endpoint?token=url-secret");
        SavedStoryStore store = new SavedStoryStore(directory);
        SavedStory saved = store.save(trace, new BuildIdentity(), "long query evidence");
        RequestTrace reopened = store.read(saved.getSavedId()).getInstance();
        assertEquals(sql.toString(), reopened.getRecords().get(0).getSql());
        assertTrue(reopened.getRequestUrl().endsWith("/endpoint?token=[masked]"));
        assertTrue(reopened.getRequestUrl().length() > 1300);
    }

    private RequestTrace trace() {
        RequestTrace trace = new RequestTrace("bounded-fault-evidence");
        trace.setRequestMethod("GET"); trace.setRequestUrl("/failure"); trace.setStartTime(1);
        trace.complete(100, 99, 500, "IOException", "token=request-secret");
        return trace;
    }
    private static String repeat(String value, int count) {
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < count; i++) output.append(value);
        return output.toString();
    }
}
