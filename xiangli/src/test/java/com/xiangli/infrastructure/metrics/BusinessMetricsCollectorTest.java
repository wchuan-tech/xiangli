package com.xiangli.infrastructure.metrics;

import com.xiangli.infrastructure.task.mapper.AsyncTaskMapper;
import com.xiangli.modules.order.mapper.VoucherOrderMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BusinessMetricsCollectorTest {
    @SuppressWarnings("unchecked")
    @Test
    void cachesTaskAndRedisMetricsAndRetainsLastValuesOnRefreshFailure() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AsyncTaskMapper tasks = mock(AsyncTaskMapper.class);
        VoucherOrderMapper orders = mock(VoucherOrderMapper.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streams = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(streams);
        when(streams.size("stream.orders")).thenReturn(12L);
        when(streams.size("stream.orders.dlq")).thenReturn(2L);
        when(redis.execute(any(RedisCallback.class))).thenReturn(new PendingMessagesSummary("g1", 4L,
                org.springframework.data.domain.Range.unbounded(), Map.of()));
        when(tasks.aggregateStatusCounts()).thenReturn(List.of(
                Map.of("type", "CANCEL_ORDER", "status", 0, "task_count", 7L),
                Map.of("type", "CANCEL_ORDER", "status", 3, "task_count", 2L),
                Map.of("type", "REFUND_ORDER", "status", 2, "task_count", 1L)));
        when(orders.aggregateStatusCounts()).thenReturn(List.of(Map.of("status", 1, "order_count", 5L)));

        BusinessMetricsCollector collector = new BusinessMetricsCollector(registry, tasks, orders, redis, new BusinessMetricsProperties());
        collector.refresh();

        assertEquals(7.0, registry.get("xiangli.async.task.backlog").tags("type", "CANCEL_ORDER", "state", "waiting").gauge().value());
        assertEquals(2.0, registry.get("xiangli.async.task.backlog").tags("type", "CANCEL_ORDER", "state", "running").gauge().value());
        assertEquals(1.0, registry.get("xiangli.async.task.failed").tags("type", "REFUND_ORDER").gauge().value());
        assertEquals(12.0, registry.get("xiangli.stream.orders.length").gauge().value());
        assertEquals(4.0, registry.get("xiangli.stream.orders.pending").gauge().value());
        assertEquals(2.0, registry.get("xiangli.dlq.length").gauge().value());
        assertEquals(5.0, registry.get("xiangli.order.status").tag("status", "1").gauge().value());

        when(tasks.aggregateStatusCounts()).thenThrow(new IllegalStateException("db unavailable"));
        when(streams.size("stream.orders")).thenThrow(new IllegalStateException("redis unavailable"));
        collector.refresh();

        assertEquals(7.0, registry.get("xiangli.async.task.backlog").tags("type", "CANCEL_ORDER", "state", "waiting").gauge().value());
        assertEquals(12.0, registry.get("xiangli.stream.orders.length").gauge().value());
        verify(tasks, times(2)).aggregateStatusCounts();
    }
}
