package com.dlz.lens.admin.storage;

import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.ExecuteType;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Redis 等待测试：验证正常阻塞等待与失败/超时越界被区分。
 */
class RedisWaitTest {
    @Test void separatesNormalWaitFromFailureAndOverrun() {
        InMemoryStorage store = new InMemoryStorage(20, 10);
        SqlRecord old = redis("BLPOP", 2037);
        old.setSlowSql(true);
        old.setTags(List.of("SLOW"));
        store.restoreRecords(List.of(old));
        assertFalse(old.isSlowSql());
        assertFalse(old.getTags().contains("SLOW"));
        assertTrue(old.getTags().contains("REDIS_WAIT"));
        SqlRecord late = redis("BRPOP", 2700);
        late.addTag("REDIS_WAIT_MS=2000");
        store.record(late);
        assertTrue(late.isSlowSql());
        assertTrue(late.getTags().contains("REDIS_WAIT_OVERRUN"));
        SqlRecord failed = redis("BLPOP", 100);
        failed.setSuccess(false);
        store.record(failed);
        assertTrue(store.getErrorRecords(20).contains(failed));
        SqlRecord get = redis("GET", 2037);
        store.record(get);
        assertTrue(get.isSlowSql());
    }

    private SqlRecord redis(String op, long duration) {
        SqlRecord record = new SqlRecord();
        record.setType(ExecuteType.REDIS);
        record.setOperationType(op);
        record.setCostMs(duration);
        return record;
    }
}
