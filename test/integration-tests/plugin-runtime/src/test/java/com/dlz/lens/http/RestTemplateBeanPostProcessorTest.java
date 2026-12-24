package com.dlz.lens.http;

import com.dlz.lens.testing.RecordingRuntime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RestTemplateBeanPostProcessor 自动包装单元测试。
 */
class RestTemplateBeanPostProcessorTest {

    private final FakeCollector collector = new FakeCollector();
    private final ObjectProvider<RecordingRuntime> provider = provider(collector);

    private static ObjectProvider<RecordingRuntime> provider(FakeCollector collector) {
        DefaultListableBeanFactory bf = new DefaultListableBeanFactory();
        bf.registerSingleton("collector", collector);
        return bf.getBeanProvider(RecordingRuntime.class);
    }

    @Test
    void wrapsRestTemplateWithInterceptor() {
        RestTemplateBeanPostProcessor bpp = new RestTemplateBeanPostProcessor(provider);
        RestTemplate rt = new RestTemplate();

        Object result = bpp.postProcessAfterInitialization(rt, "restTemplate");

        assertSame(rt, result);
        List<ClientHttpRequestInterceptor> interceptors = rt.getInterceptors();
        assertEquals(1, interceptors.size());
        assertTrue(interceptors.get(0) instanceof LensClientHttpRequestInterceptor);
    }

    @Test
    void doesNotDoubleWrap() {
        RestTemplateBeanPostProcessor bpp = new RestTemplateBeanPostProcessor(provider);
        RestTemplate rt = new RestTemplate();

        bpp.postProcessAfterInitialization(rt, "restTemplate");
        bpp.postProcessAfterInitialization(rt, "restTemplate");

        assertEquals(1, rt.getInterceptors().size());
    }

    @Test
    void nonRestTemplateBeanUntouched() {
        RestTemplateBeanPostProcessor bpp = new RestTemplateBeanPostProcessor(provider);
        String bean = "hello";

        assertSame(bean, bpp.postProcessAfterInitialization(bean, "someBean"));
    }
}
