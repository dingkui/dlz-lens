package com.dlz.lens.admin.api;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ws.SqlWebSocketHandler;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.analysis.StoryCatalog;
import com.dlz.lens.admin.analysis.StoryCompiler;
import com.dlz.lens.admin.analysis.StoryObservation;
import com.dlz.lens.admin.analysis.StoryType;
import com.dlz.lens.admin.model.RequestTrace;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 控制台故事 REST API 测试：验证目录分页、详情与 doctor 证据接口。
 */
class ConsoleStoryApiTest {
    @Test
    void paginatesCatalogAndExposesDetailsAndDoctorEvidence() {
        AdminProcessingConfig config = new AdminProcessingConfig();
        config.setBuildVersion("api-test");
        AdminEventProcessor collector = new AdminEventProcessor(config);
        StoryCompiler compiler = collector.getStoryEngine().getCompiler();
        StoryCatalog catalog = collector.getStoryEngine().getCatalog();
        catalog.observe(compiler.compile(trace("one", ExecuteType.SELECT, "select * from orders where id=1"), build()), compiler.normalizerVersion());
        catalog.observe(compiler.compile(trace("two", ExecuteType.UPDATE, "update orders set state='PAID' where id=1"), build()), compiler.normalizerVersion());

        LensAdminProperties properties = new LensAdminProperties();
        properties.setInsecureLocalMode(true);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        ConsoleController controller = new ConsoleController(collector.getStorage(), properties,
                beans.getBeanProvider(SqlWebSocketHandler.class), collector);

        ResponseEntity<Map<String, Object>> page = controller.getStoryTypes(null, 0, 1, null);
        assertEquals(200, page.getStatusCodeValue());
        assertEquals(2, page.getBody().get("total"));
        assertEquals(true, page.getBody().get("truncated"));
        assertEquals(1, ((java.util.List<?>) page.getBody().get("types")).size());

        StoryType type = catalog.getTypes().get(0);
        assertEquals(type.getStoryTypeId(), controller.getStoryType(type.getStoryTypeId(), null).getBody().getStoryTypeId());
        assertEquals(404, controller.getStoryType("missing", null).getStatusCodeValue());

        Map<String, Object> doctor = controller.getStoryDoctor(null).getBody();
        assertEquals(1, doctor.get("familyCount"));
        assertEquals(2, doctor.get("typeCount"));
        assertTrue(doctor.containsKey("callerCoverage"));
        assertTrue(doctor.containsKey("queueDepth"));
        assertTrue(doctor.containsKey("store"));
    }

    private RequestTrace trace(String id, ExecuteType type, String sql) {
        RequestTrace trace = new RequestTrace(id);
        trace.setStoryInstanceId(id);
        trace.setRequestMethod("POST");
        trace.setRouteTemplate("/orders/{id}");
        trace.setEntryClassName("example.OrderController");
        trace.setEntryMethodName("update");
        SqlRecord record = new SqlRecord();
        record.setStoryInstanceId(id); record.setLaneId("main");
        record.setType(type); record.setOperationType(type.name()); record.setSql(sql);
        trace.addRecord(record);
        trace.complete(System.currentTimeMillis(), 10, 200, null, null);
        return trace;
    }

    private BuildIdentity build() {
        BuildIdentity build = new BuildIdentity();
        build.setAppName("orders"); build.setVersion("v1"); build.setBuildId("orders:v1:test");
        return build;
    }
}
