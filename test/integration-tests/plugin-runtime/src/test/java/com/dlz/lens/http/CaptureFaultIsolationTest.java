package com.dlz.lens.http;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.plugin.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.*;
import org.springframework.web.reactive.function.client.*;
import reactor.core.publisher.Mono;
import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CaptureFaultIsolationTest {
    @Test void reactiveCaptureFailurePreservesResponseAndOriginalExceptionWithoutRetry() {
        for (boolean failAtStart : new boolean[]{true,false}) {
            FakeCollector collector = new FakeCollector() {
                @Override public CaptureRecord newRecord(ExecuteType t,String s,int depth) {
                    if(failAtStart) throw new LinkageError("incompatible capture API");
                    return super.newRecord(t,s,depth);
                }
                @Override public void finish(CaptureRecord r,long n,boolean ok,Throwable error) { throw new IllegalStateException("capture failed"); }
            };
            DefaultListableBeanFactory beans=new DefaultListableBeanFactory(); beans.registerSingleton("collector",collector);
            LensExchangeFilterFunction filter=new LensExchangeFilterFunction(beans.getBeanProvider(RecordingRuntime.class));
            ClientRequest request=ClientRequest.create(HttpMethod.GET,URI.create("http://test/items")).build();
            ClientResponse response=ClientResponse.create(HttpStatus.OK).build();
            AtomicInteger calls=new AtomicInteger();
            assertSame(response,filter.filter(request,r->{calls.incrementAndGet();return Mono.just(response);}).block());
            assertEquals(1,calls.get()); calls.set(0);
            IllegalArgumentException failure=new IllegalArgumentException("business failure");
            assertSame(failure,assertThrows(IllegalArgumentException.class,()->filter.filter(request,r->{calls.incrementAndGet();return Mono.error(failure);}).block()));
            assertEquals(1,calls.get());
        }
    }
}
