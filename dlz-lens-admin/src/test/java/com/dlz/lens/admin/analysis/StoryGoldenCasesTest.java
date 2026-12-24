package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.model.RequestTrace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Golden classification cases for dynamic values, loops, outcomes and behavior changes. */
class StoryGoldenCasesTest {
    private final StoryCompiler compiler = new StoryCompiler();

    @ParameterizedTest(name = "stable case {0}")
    @MethodSource("stableCases")
    void dynamicValuesStayInOneType(String name, String id, String literal, int repeats) {
        StoryObservation baseline = compiler.compile(trace("base", "1", "1", 1, "SELECT", 200), build());
        StoryObservation candidate = compiler.compile(trace(name, id, literal, repeats, "SELECT", 200), build());
        assertEquals(baseline.getStoryTypeId(), candidate.getStoryTypeId());
    }

    static Stream<Arguments> stableCases() {
        return Stream.of(
                Arguments.of("numeric-2", "2", "2", 1),
                Arguments.of("numeric-42", "42", "42", 1),
                Arguments.of("numeric-long", "900000001", "900000001", 1),
                Arguments.of("uuid-a", "123e4567-e89b-12d3-a456-426614174000", "10", 1),
                Arguments.of("uuid-b", "123e4567-e89b-12d3-a456-426614174999", "11", 1),
                Arguments.of("hex-a", "0123456789abcdef", "12", 1),
                Arguments.of("hex-b", "fedcba9876543210", "13", 1),
                Arguments.of("leading-zero", "00042", "14", 1),
                Arguments.of("loop-2", "21", "21", 2),
                Arguments.of("loop-3", "22", "22", 3),
                Arguments.of("loop-5", "23", "23", 5),
                Arguments.of("negative", "24", "-24", 1),
                Arguments.of("decimal", "25", "25.5", 1),
                Arguments.of("large-decimal", "26", "26000.75", 1),
                Arguments.of("string-a", "27", "'alice'", 1),
                Arguments.of("string-b", "28", "'bob'", 1),
                Arguments.of("unicode-string", "29", "'用户'", 1),
                Arguments.of("escaped-string", "30", "'a-b_c'", 1),
                Arguments.of("query-value-a", "31", "31", 2),
                Arguments.of("query-value-b", "32", "32", 3)
        );
    }

    @Test
    void semanticBehaviorAndOutcomeCreateNewTypes() {
        StoryObservation select = compiler.compile(trace("select", "1", "1", 1, "SELECT", 200), build());
        StoryObservation update = compiler.compile(trace("update", "1", "1", 1, "UPDATE", 200), build());
        StoryObservation serverError = compiler.compile(trace("error", "1", "1", 1, "SELECT", 500), build());
        assertNotEquals(select.getStoryTypeId(), update.getStoryTypeId());
        assertNotEquals(select.getStoryTypeId(), serverError.getStoryTypeId());
    }

    @Test
    void repeatCountIsMetricAndFindingWithoutSplittingType() {
        StoryObservation once = compiler.compile(trace("once", "1", "1", 1, "SELECT", 200), build());
        StoryObservation repeated = compiler.compile(trace("repeated", "2", "2", 6, "SELECT", 200), build());
        assertEquals(once.getStoryTypeId(), repeated.getStoryTypeId());
        assertEquals(1L, once.getMetrics().get("SQL.count"));
        assertEquals(6L, repeated.getMetrics().get("SQL.count"));
        assertTrue(repeated.getFindings().stream().anyMatch(f -> f.getKind() == FindingKind.N_PLUS_ONE));
    }

    @Test
    void structureAfterPresentationLimitStillChangesExactQueryVariant() {
        String prefix = "select " + String.join("", java.util.Collections.nCopies(310, "a"));
        StoryObservation left = compiler.compile(trace("long-a", "1", prefix + " from alpha", 1, "SELECT", 200), build());
        StoryObservation right = compiler.compile(trace("long-b", "1", prefix + " from beta", 1, "SELECT", 200), build());
        assertEquals(left.getStoryTypeId(), right.getStoryTypeId());
        assertNotEquals(left.getQueryVariantSignatures().values().iterator().next(),
                right.getQueryVariantSignatures().values().iterator().next());
        assertTrue(left.getQueryVariantSignatures().values().iterator().next().length() > 300);
    }

    private RequestTrace trace(String instance, String pathId, String literal, int repeats,
                               String operation, int status) {
        RequestTrace trace = new RequestTrace(instance);
        trace.setStoryInstanceId(instance);
        trace.setDistributedTraceId("distributed");
        trace.setRequestMethod("GET");
        trace.setRequestUrl("/orders/" + pathId + "?token=secret");
        trace.setRouteTemplate("/orders/{id}");
        trace.setEntryClassName("example.OrderController");
        trace.setEntryMethodName("get");
        String parent = null;
        int sequence = 1;
        for (int i = 0; i < repeats; i++) {
            SqlRecord sql = new SqlRecord();
            sql.setStoryInstanceId(instance);
            sql.setLaneId("main");
            sql.setParentEventId(parent);
            sql.setSeqInTrace(sequence++);
            sql.setType("UPDATE".equals(operation) ? ExecuteType.UPDATE : ExecuteType.SELECT);
            sql.setOperationType(operation);
            sql.setSql(("UPDATE".equals(operation) ? "update orders set seen = 1 where id = "
                    : "select * from orders where id = ") + literal);
            trace.addRecord(sql);
            parent = sql.getId();
        }
        SqlRecord http = new SqlRecord();
        http.setStoryInstanceId(instance);
        http.setLaneId("main");
        http.setParentEventId(parent);
        http.setSeqInTrace(sequence);
        http.setType(ExecuteType.HTTP);
        http.setOperationType("HTTP");
        http.setSql("GET https://inventory/items/" + pathId + "?authorization=secret");
        trace.addRecord(http);
        trace.complete(System.currentTimeMillis(), 10, status, status >= 500 ? "RemoteFailure" : null, null);
        return trace;
    }

    private BuildIdentity build() {
        BuildIdentity build = new BuildIdentity();
        build.setAppName("orders");
        build.setBuildId("orders:test:test");
        return build;
    }
}
