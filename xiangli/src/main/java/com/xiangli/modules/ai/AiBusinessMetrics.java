package com.xiangli.modules.ai;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
@ConditionalOnProperty(prefix = "xiangli.metrics.business", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AiBusinessMetrics {
    private static final Set<String> REASONS = Set.of("timeout", "exception", "capability", "key", "bulkhead", "other");
    private final MeterRegistry registry;

    public AiBusinessMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void fallback(String reason) {
        String safeReason = REASONS.contains(reason) ? reason : "other";
        registry.counter("xiangli.ai.fallback", "reason", safeReason).increment();
    }

    public void guardFailure() {
        registry.counter("xiangli.ai.guard.failures").increment();
    }

    public void guardUnavailable() {
        registry.counter("xiangli.ai.guard.unavailable").increment();
    }
}
