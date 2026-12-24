package example.redis;

import org.springframework.data.redis.connection.RedisConnection;

public final class RedisUseCase {
    private RedisUseCase() {}
    public static byte[] lookup(RedisConnection connection, byte[] key) { return connection.get(key); }
}
