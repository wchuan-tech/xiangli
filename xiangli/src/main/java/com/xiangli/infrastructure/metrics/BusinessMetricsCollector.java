package com.xiangli.infrastructure.metrics;

import com.xiangli.infrastructure.task.AsyncTask;
import com.xiangli.infrastructure.task.mapper.AsyncTaskMapper;
import com.xiangli.modules.order.mapper.VoucherOrderMapper;
import com.xiangli.modules.order.enums.SeckillKeyEnum;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
public class BusinessMetricsCollector {
    private static final Set<String> TASK_TYPES = Set.of("CANCEL_ORDER", "REFUND_ORDER", "other");
    private static final Set<String> ORDER_STATUSES = Set.of("1", "2", "3", "4", "5", "6", "other");
    private final MeterRegistry registry;
    private final AsyncTaskMapper tasks;
    private final VoucherOrderMapper orders;
    private final StringRedisTemplate redis;
    private final BusinessMetricsProperties properties;
    private final Map<String, AtomicLong> gauges = new ConcurrentHashMap<>();

    public BusinessMetricsCollector(MeterRegistry registry, AsyncTaskMapper tasks, VoucherOrderMapper orders,
                                    StringRedisTemplate redis,
                                    BusinessMetricsProperties properties) {
        this.registry = registry;
        this.tasks = tasks;
        this.orders = orders;
        this.redis = redis;
        this.properties = properties;
        setGauge("xiangli.ai.daily.token.budget", Tags.empty(), properties.getDailyTokenBudget());
    }

    @Scheduled(fixedDelayString = "${xiangli.metrics.business.refresh-millis:20000}")
    public void refresh() {
        refreshTasks();
        refreshOrders();
        refreshRedis();
    }

    private void refreshOrders() {
        try {
            Map<String, Long> counts = new ConcurrentHashMap<>();
            for (Map<String, Object> row : orders.aggregateStatusCounts()) {
                String rawStatus = String.valueOf(value(row, "status"));
                String status = ORDER_STATUSES.contains(rawStatus) ? rawStatus : "other";
                counts.put(status, ((Number) value(row, "order_count")).longValue());
            }
            ORDER_STATUSES.forEach(status -> setGauge("xiangli.order.status", Tags.of("status", status),
                    counts.getOrDefault(status, 0L)));
        } catch (Exception e) {
            log.warn("刷新订单状态指标失败，保留上次采样值", e);
        }
    }

    private void refreshTasks() {
        try {
            Map<String, long[]> counts = new ConcurrentHashMap<>();
            for (Map<String, Object> row : tasks.aggregateStatusCounts()) {
                String rawType = String.valueOf(value(row, "type"));
                String type = TASK_TYPES.contains(rawType) ? rawType : "other";
                int status = ((Number) value(row, "status")).intValue();
                long count = ((Number) value(row, "task_count")).longValue();
                long[] byStatus = counts.computeIfAbsent(type, ignored -> new long[4]);
                if (status >= 0 && status < byStatus.length) byStatus[status] = count;
            }
            TASK_TYPES.forEach(type -> {
                long[] byStatus = counts.getOrDefault(type, new long[4]);
                setGauge("xiangli.async.task.backlog", Tags.of("type", type, "state", "waiting"), byStatus[AsyncTask.STATUS_WAITING]);
                setGauge("xiangli.async.task.backlog", Tags.of("type", type, "state", "running"), byStatus[AsyncTask.STATUS_RUNNING]);
                setGauge("xiangli.async.task.failed", Tags.of("type", type), byStatus[AsyncTask.STATUS_FAILED]);
            });
            setGauge("xiangli.async.task.backlog", Tags.of("type", "all", "state", "waiting"), sum(counts, AsyncTask.STATUS_WAITING));
            setGauge("xiangli.async.task.backlog", Tags.of("type", "all", "state", "running"), sum(counts, AsyncTask.STATUS_RUNNING));
            setGauge("xiangli.async.task.failed", Tags.of("type", "all"), sum(counts, AsyncTask.STATUS_FAILED));
        } catch (Exception e) {
            log.warn("刷新异步任务业务指标失败，保留上次采样值", e);
        }
    }

    private void refreshRedis() {
        try {
            Long streamLength = redis.opsForStream().size(SeckillKeyEnum.ORDER_STREAM.key());
            PendingMessagesSummary pending = redis.execute((RedisCallback<PendingMessagesSummary>) connection ->
                    connection.streamCommands().xPending(
                            SeckillKeyEnum.ORDER_STREAM.key().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            SeckillKeyEnum.ORDER_STREAM_GROUP.key()));
            Long dlqLength = redis.opsForStream().size(SeckillKeyEnum.ORDER_STREAM_DLQ.key());
            if (streamLength != null) setGauge("xiangli.stream.orders.length", Tags.empty(), streamLength);
            if (pending != null) setGauge("xiangli.stream.orders.pending", Tags.empty(), pending.getTotalPendingMessages());
            if (dlqLength != null) setGauge("xiangli.dlq.length", Tags.empty(), dlqLength);
        } catch (Exception e) {
            log.warn("刷新 Redis 业务指标失败，保留上次采样值", e);
        }
    }

    private void setGauge(String name, Tags tags, long value) {
        String key = name + tags;
        AtomicLong backing = gauges.computeIfAbsent(key, ignored -> {
            AtomicLong atomic = new AtomicLong();
            registry.gauge(name, tags, atomic, AtomicLong::get);
            return atomic;
        });
        backing.set(value);
    }

    private static Object value(Map<String, Object> row, String key) {
        return row.entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(key))
                .map(Map.Entry::getValue).findFirst().orElseThrow(() -> new IllegalStateException("Missing aggregate column " + key));
    }

    private static long sum(Map<String, long[]> counts, int status) {
        return counts.values().stream().mapToLong(values -> values[status]).sum();
    }
}
