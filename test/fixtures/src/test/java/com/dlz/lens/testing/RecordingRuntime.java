package com.dlz.lens.testing;
import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.transport.EventTransport;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.TraceCompletion;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
/** Test-only transport sink. No query cache exists in the production runtime. */
public class RecordingRuntime extends ClientCaptureRuntime {
    private final Evidence evidence=new Evidence();
    public RecordingRuntime(CaptureConfig config) {
        super(config);
        setRemoteEventTransport(new EventTransport(){
            public void publish(EventRecord event){evidence.events.add((CaptureRecord)event);}
            public void complete(TraceCompletion completion) {
                synchronized (evidence) {
                    evidence.completions.add(completion);
                    evidence.notifyAll();
                }
            }
        });
    }
    /** A zero-IO request has no queued events. Wait for delivery of its completion itself. */
    public List<RecordedRequest> awaitTraces(int count) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        synchronized (evidence) {
            while (evidence.completions.size() < count) {
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new AssertionError("Expected " + count + " completions, received " + evidence.completions.size());
                java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(evidence, left);
            }
            return evidence.getAllTraces();
        }
    }

    public Evidence getEvidence(){
        long deadline=System.nanoTime()+1_000_000_000L;
        while(getQueueSize()>0 && System.nanoTime()<deadline)pause();
        pause();return evidence;
    }
    private static void pause(){try{Thread.sleep(30);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
    public static class Evidence {
        final List<CaptureRecord> events=new CopyOnWriteArrayList<>();
        final List<TraceCompletion> completions=new CopyOnWriteArrayList<>();
        public int size(){return events.size();}
        public List<CaptureRecord> getLatest(int limit){List<CaptureRecord> out=new ArrayList<>(events);Collections.reverse(out);return out.subList(0,Math.min(limit,out.size()));}
        public CaptureRecord getById(String id){return events.stream().filter(e->id.equals(e.getId())).findFirst().orElse(null);}
        public List<CaptureRecord> getByTraceId(String id){List<CaptureRecord> out=new ArrayList<>();for(CaptureRecord e:events)if(id.equals(e.getTraceId()))out.add(e);return out;}
        public List<RecordedRequest> getAllTraces(){List<RecordedRequest> out=new ArrayList<>();for(TraceCompletion c:completions)out.add(new RecordedRequest(c,events));return out;}
        public RecordedRequest getTrace(String id){return getAllTraces().stream().filter(t->id.equals(t.getStoryInstanceId())).findFirst().orElse(null);}
    }
    public static class RecordedRequest extends TraceCompletion {
        private final TraceCompletion c; private final List<CaptureRecord> events;
        RecordedRequest(TraceCompletion c,List<CaptureRecord> events){this.c=c;this.events=events;}
        public String getStoryInstanceId(){return c.getStoryInstanceId();}public String getDistributedTraceId(){return c.getTraceId();}
        public String getTraceId(){return c.getTraceId();} public String getRequestUrl(){return c.getRequestUrl();}
        public int getHttpStatus(){return c.getHttpStatus();}public boolean isCompleted(){return true;}
        public boolean isHasError(){return c.getHttpStatus()>=400 || c.getErrorType()!=null;}
        public boolean isBaselineEligible(){return c.getDroppedEventCount()==0;}
        public int getDroppedEventCount(){return c.getDroppedEventCount();}
        public java.util.List<com.dlz.lens.protocol.model.ExceptionDetail> getRequestExceptionDetails(){return c.getExceptionDetails();}
        public String getRequestErrorMessage(){return c.getErrorMessage();}
        public List<CaptureRecord> getRecords(){List<CaptureRecord> out=new ArrayList<>();for(CaptureRecord e:events)if(c.getStoryInstanceId().equals(e.getStoryInstanceId()))out.add(e);return out;}
    }
}
