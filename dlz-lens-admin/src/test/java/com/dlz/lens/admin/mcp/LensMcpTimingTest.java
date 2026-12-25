package com.dlz.lens.admin.mcp;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * MCP 耗时测试：验证已终结请求只报告耗时下界（未完整证据不给精确值）。
 */
class LensMcpTimingTest {
    @Test void reportsOnlyALowerBoundForFinalizedRequests() {
        var gap = LensMcpTools.timing(Map.of("evidenceFinalized", true, "totalCostMs", 2090,
                "records", List.of(Map.of("type", "METHOD", "costMs", 2090), Map.of("costMs", 3), Map.of("costMs", 5))));
        assertEquals(2082L, gap.get("unattributedLowerBoundMs"));
        assertEquals(8L, gap.get("recordedCostSumMs"));
        assertEquals(0L, LensMcpTools.timing(Map.of("evidenceFinalized", true, "totalCostMs", 10,
                "records", List.of(Map.of("costMs", 7), Map.of("costMs", 8)))).get("unattributedLowerBoundMs"));
        assertFalse(LensMcpTools.timing(Map.of("evidenceFinalized", false))
                .containsKey("unattributedLowerBoundMs"));
    }
}
