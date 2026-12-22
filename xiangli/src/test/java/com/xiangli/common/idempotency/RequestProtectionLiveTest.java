package com.xiangli.common.idempotency;

import com.xiangli.common.ratelimit.RateLimitInterceptor;
import com.xiangli.common.ratelimit.RateLimitProperties;
import com.xiangli.common.ratelimit.SlidingWindowLimiter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xiangli.common.idempotency.IdempotencyFilterTest.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "redis.test.port", matches = "[0-9]+")
class RequestProtectionLiveTest {
    final LettuceConnectionFactory factory = new LettuceConnectionFactory("127.0.0.1", Integer.getInteger("redis.test.port"));
    final String key = UUID.randomUUID().toString();
    final String path = "/voucher-order/42/pay";
    final AtomicInteger count = new AtomicInteger();
    final Action success = response -> {
        count.incrementAndGet();
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"success\":true}");
    };
    StringRedisTemplate redis;
    IdempotencyFilter filter;

    @BeforeEach
    void start() {
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        filter = filter(redis);
    }

    @AfterEach
    void close() {
        try {
            for (String suffix : List.of(key, key + "_2")) {
                for (String prefix : List.of("1:POST:" + path, "2:POST:" + path, "1:POST:/voucher-order/43/pay")) {
                    redis.delete("idem:" + prefix + ":" + suffix);
                }
            }
            redis.delete("rl:" + key + ":user:1");
        } finally {
            factory.destroy();
        }
    }

    @Test
    void slidingWindowCountsSameMillisecondAndExpiresOldest() {
        var service = new SlidingWindowLimiter(redis);
        var rule = new RateLimitProperties.Rule(key, List.of("POST"), "/ai/chat", 2, Duration.ofSeconds(60), "user");
        assertEquals(0, service.retryAfter(rule, "user:1", 1000));
        assertEquals(0, service.retryAfter(rule, "user:1", 1000));
        assertEquals(2, service.retryAfter(rule, "user:1", 59999));
        assertEquals(1, service.retryAfter(rule, "user:1", 60999));
        assertEquals(0, service.retryAfter(rule, "user:1", 61000));
    }

    @Test
    void publicCodeEndpointSeparatesPhoneAndIpAndTrustsForwardingOnlyWhenEnabled() throws Exception {
        var props = new RateLimitProperties();
        props.setRules(List.of(new RateLimitProperties.Rule(key, List.of("POST"), "/user/code", 1,
                Duration.ofSeconds(5), "ip+phone")));
        var interceptor = new RateLimitInterceptor(new SlidingWindowLimiter(redis), props);
        var request = new MockHttpServletRequest("POST", "/user/code");
        request.setParameter("phone", "first");
        var result = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(request, result, this));
        request.addHeader("X-Forwarded-For", "192.0.2.1, 192.0.2.2");
        assertFalse(interceptor.preHandle(request, result, this));
        assertEquals(429, result.getStatus());
        assertTrue(Integer.parseInt(result.getHeader("Retry-After")) > 0);
        request.setRemoteAddr("192.0.2.2");
        assertTrue(interceptor.preHandle(request, result, this));
        props.setTrustForwardedHeaders(true);
        assertTrue(interceptor.preHandle(request, result, this));
        request.setParameter("phone", "second");
        assertTrue(interceptor.preHandle(request, result, this));
    }

    @Test
    void duplicateReplaysExactBusinessFailureButUserPathAndKeyAreIndependent() throws Exception {
        var first = call(filter, 1, path, key, r -> {
            r.setStatus(422);
            r.setContentType("application/json;charset=UTF-8");
            r.getWriter().write("{\"success\":false,\"errorMsg\":\"余额不足\"}");
        });
        var replay = call(filter(redis), 1, path, key, r -> fail());
        assertEquals(422, replay.getStatus());
        assertEquals(first.getContentType(), replay.getContentType());
        assertArrayEquals(first.getContentAsByteArray(), replay.getContentAsByteArray());
        assertEquals("true", replay.getHeader("Idempotent-Replayed"));
        call(filter, 2, path, key, success);
        call(filter, 1, "/voucher-order/43/pay", key, success);
        call(filter, 1, path, key + "_2", success);
        assertEquals(3, count.get());
    }

    @Test
    void concurrentOwnerAloneExecutes() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(() -> call(filter, 1, path, key, r -> {
                entered.countDown();
                assertTrue(assertDoesNotThrow(() -> release.await(10, TimeUnit.SECONDS)));
                success.run(r);
            }));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var conflict = call(filter(redis), 1, path, key, success);
                assertEquals(409, conflict.getStatus());
                assertEquals("1", conflict.getHeader("Retry-After"));
                assertTrue(conflict.getContentAsString().contains("请求正在处理中，请勿重复提交"));
            } finally {
                release.countDown();
            }
            assertArrayEquals(first.get().getContentAsByteArray(), call(filter, 1, path, key, success).getContentAsByteArray());
            assertEquals(1, count.get());
        }
    }

    @Test
    void exceptionServerErrorAndBinaryPermitRetry() throws Exception {
        assertThrows(IllegalStateException.class, () -> call(filter, 1, path, key, r -> {
            throw new IllegalStateException();
        }));
        assertEquals(503, call(filter, 1, path, key, r -> {
            r.setContentType("application/json");
            r.setStatus(503);
        }).getStatus());
        call(filter, 1, path, key, r -> r.setContentType("application/octet-stream"));
        call(filter, 1, path, key, success);
        assertEquals(1, count.get());
    }

    @Test
    void staleOwnerCannotOverwriteOrDeleteNewClaim() throws Exception {
        String name = "idem:1:POST:" + path + ":" + key;
        call(filter, 1, path, key, r -> {
            redis.opsForValue().set(name, "IN_PROGRESS|other", Duration.ofSeconds(60));
            success.run(r);
        });
        assertEquals("IN_PROGRESS|other", redis.opsForValue().get(name));
    }
}
