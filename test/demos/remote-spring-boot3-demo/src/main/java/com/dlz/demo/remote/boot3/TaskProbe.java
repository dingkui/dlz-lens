package com.dlz.demo.remote.boot3;

import com.dlz.lens.client.capture.LensTasks;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.protocol.model.TriggerType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Isolated test fixture. No scheduler or message broker required. */
@RestController
@ConditionalOnProperty(name = "lens.demo.task-probe", havingValue = "true")
public class TaskProbe {
    private final LensTasks tasks;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher publisher;

    public TaskProbe(LensTasks tasks, JdbcTemplate jdbc, ApplicationEventPublisher publisher) {
        this.tasks = tasks;
        this.jdbc = jdbc;
        this.publisher = publisher;
    }

    record ScanFinished() {}

    @EventListener
    public void afterScan(ScanFinished event) {
        jdbc.queryForObject("SELECT 1", Integer.class);
    }

    @PostMapping("/api/task-probe")
    public void probe() {
        String correlation = RuntimeTraceContext.currentTraceId();
        tasks.run(TriggerType.SCHEDULED, "demo.scan", correlation,
                () -> publisher.publishEvent(new ScanFinished()));
        IllegalStateException rejection = new IllegalStateException("demo attempt failed");
        try {
            tasks.run(TriggerType.QUEUE, "demo.consume", correlation, () -> {
                jdbc.queryForObject("SELECT 2", Integer.class);
                throw rejection;
            });
        } catch (IllegalStateException error) {
            if (error != rejection) throw error;
        }
        tasks.run(TriggerType.QUEUE, "demo.consume", correlation,
                () -> jdbc.queryForObject("SELECT 3", Integer.class));
        tasks.run(TriggerType.MESSAGE, "demo.consume", correlation, () -> {});
    }
}
