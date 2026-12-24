package com.dlz.lens.http;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 测试用采集器替身：同步记录，避免真实异步消费线程带来的时序不确定性。
 */
class FakeCollector extends RecordingRuntime {

    final List<CaptureRecord> records = new CopyOnWriteArrayList<>();
    volatile boolean started = true;

    FakeCollector() {
        super(new CaptureConfig());
    }

    @Override
    public boolean isStarted() {
        return started;
    }

    @Override
    public CaptureRecord newRecord(ExecuteType type, String sql, int callerSkipDepth) {
        CaptureRecord r = new CaptureRecord();
        r.setType(type);
        r.setSql(sql);
        r.setOperationType(type.name());
        return r;
    }

    @Override
    public void finish(CaptureRecord record, long startNanos, boolean success, Throwable error) {
        record.setCostMs((System.nanoTime() - startNanos) / 1_000_000);
        record.setSuccess(success);
        if (error != null) {
            record.markFailed(error);
        }
        records.add(record);
    }
}
