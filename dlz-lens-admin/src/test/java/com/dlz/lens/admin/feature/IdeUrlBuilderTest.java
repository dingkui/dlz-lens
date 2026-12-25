package com.dlz.lens.admin.feature;
import com.dlz.lens.protocol.model.CallerInfo;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/**
 * IDE 链接构建测试：验证链接使用解析后的路径、编码查询参数与实际行号。
 */
class IdeUrlBuilderTest {
    @Test
    void ideLinksUseResolvedPathEncodedQueryAndActualLine() {
        CallerInfo caller = new CallerInfo("sample.Order", "load", "Order.java", 42);
        caller.setFilePath("D:\\work space\\订单\\Order.java");
        IdeUrlBuilder.IdeJump jump = IdeUrlBuilder.buildForCaller(caller, "idea");
        assertEquals(caller.getFilePath(), jump.filePath);
        assertTrue(jump.url.contains("?file=D%3A%5Cwork%20space"));
        assertTrue(jump.url.endsWith("&line=42"));
        assertTrue(IdeUrlBuilder.buildForCaller(caller, "vscode").url.startsWith("vscode://file/D:/work%20space/"));
        caller.setLineNumber(-1);
        assertNull(IdeUrlBuilder.buildForCaller(caller, "idea"));
    }
}
