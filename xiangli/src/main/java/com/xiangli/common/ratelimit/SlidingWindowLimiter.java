package com.xiangli.common.ratelimit;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SlidingWindowLimiter {
    private final StringRedisTemplate redis;
    private static final DefaultRedisScript<Long> CHECK = new DefaultRedisScript<>("""
            local now, window, limit = tonumber(ARGV[1]), tonumber(ARGV[2]), tonumber(ARGV[3])
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - window)
            if redis.call('ZCARD', KEYS[1]) >= limit then
                local first = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
                return math.max(1, math.ceil((tonumber(first[2]) + window - now) / 1000))
            end
            redis.call('ZADD', KEYS[1], now, ARGV[4])
            redis.call('PEXPIRE', KEYS[1], window)
            return 0
            """, Long.class);

    /** 0 表示放行，正数是重试秒数。同一毫秒的请求使用独立成员。 */
    public long retryAfter(RateLimitProperties.Rule rule, String identity, long now) {
        return redis.execute(CHECK, List.of("rl:" + rule.name() + ":" + identity),
                Long.toString(now), Long.toString(rule.window().toMillis()),
                Integer.toString(rule.limit()), UUID.randomUUID().toString());
    }
}
