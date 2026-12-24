package com.dlz.lens.it.boot3;

import com.dlz.lens.jdbc.proxy.ProxyDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "dlz.lens.enabled=true",
        "dlz.lens.server-url=http://127.0.0.1:1",
        "dlz.lens.token=test-token",
        "dlz.lens.story-persistence-enabled=false",
        "dlz.lens.storage.enabled=false",
        "dlz.lens.websocket-enabled=false"
})
@AutoConfigureMockMvc
class Boot3ConsumerIntegrationTest {
    @Autowired private MockMvc mvc;
    @Autowired private DataSource dataSource;

    @Test
    void discoversStarterAndObservesBusinessRequest() throws Exception {
        assertThat(ProxyDataSource.isWrapped(dataSource)).isTrue();

        mvc.perform(get("/probe"))
                .andExpect(status().isOk())
                .andExpect(content().string("1"))
                .andExpect(header().string("X-Trace-Id", not(emptyOrNullString())))
                .andExpect(header().string("X-DLZ-Story-Id", not(emptyOrNullString())));

        mvc.perform(get("/lens/api/auth-status"))
                .andExpect(status().isNotFound());
    }
}
