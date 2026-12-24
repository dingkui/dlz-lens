package com.dlz.demo;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite:target/lens-dlz-web-demo-test.db",
        "dlz.lens.server-url=http://127.0.0.1:1",
        "dlz.lens.token=demo-test-only",
        "dlz.lens.spool-enabled=false",
        "dlz.lens.build-version=smoke-test"
})
@AutoConfigureMockMvc
class DlzWebLensDemoSmokeTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void shouldObserveDlzDbThroughTheSharedDataSource() throws Exception {
        mvc.perform(post("/api/db/seed"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", not(emptyOrNullString())))
                .andExpect(header().string("X-DLZ-Story-Id", not(emptyOrNullString())))
                .andExpect(jsonPath("$.customers").value(3))
                .andExpect(jsonPath("$.orders").value(5));

        mvc.perform(get("/api/db/orders/page").param("pageNum", "1").param("pageSize", "3"))
                .andExpect(status().isOk());

        mvc.perform(get("/lens/api/auth-status"))
                .andExpect(status().isNotFound());
    }
}
