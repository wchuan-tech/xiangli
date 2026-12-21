package com.xiangli.infrastructure.metrics;

import com.xiangli.infrastructure.task.mapper.AsyncTaskMapper;
import com.xiangli.modules.order.mapper.VoucherOrderMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
@EnableConfigurationProperties(BusinessMetricsProperties.class)
public class BusinessMetricsConfiguration {
    @Bean
    @ConditionalOnProperty(prefix = "xiangli.metrics.business", name = "enabled", havingValue = "true", matchIfMissing = true)
    BusinessMetricsCollector businessMetricsCollector(MeterRegistry registry, AsyncTaskMapper tasks,
                                                       VoucherOrderMapper orders, StringRedisTemplate redis,
                                                       BusinessMetricsProperties properties) {
        return new BusinessMetricsCollector(registry, tasks, orders, redis, properties);
    }
}
