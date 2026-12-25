package com.dlz.lens.starter.config;

import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 路由登记测试：验证上报 HTTP 方法与模板且不调用 Controller。
 */
class MappingRegistrationTest {
    public void save() {}

    @Test void reportsHttpVerbsAndTemplatesWithoutInvokingTheController() throws Exception {
        RequestMappingHandlerMapping mapping=new RequestMappingHandlerMapping();
        mapping.registerMapping(RequestMappingInfo.paths("/orders/{id}")
                .methods(RequestMethod.POST, RequestMethod.PUT).build(),this,getClass().getMethod("save"));
        java.util.List<java.util.Map<String,String>> rows=MappingRegistration.collect(mapping);
        assertEquals(2,rows.size());
        assertTrue(rows.stream().allMatch(row->row.get("route").equals("/orders/{id}")
                && row.get("handler").endsWith("#save")));
        assertTrue(rows.stream().anyMatch(row->row.get("method").equals("POST")));
    }
}
