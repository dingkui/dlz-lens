package example.redis;

import io.lettuce.core.api.StatefulRedisConnection;

public final class LettuceUseCase {
    private LettuceUseCase() {}
    public static String lookup(StatefulRedisConnection<String, String> connection, String key) {
        return connection.sync().get(key);
    }
}
