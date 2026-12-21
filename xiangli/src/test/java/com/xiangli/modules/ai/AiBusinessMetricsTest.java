package com.xiangli.modules.ai;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiBusinessMetricsTest {
    @Test
    void fallbackReasonsAreLowCardinalityAndGuardCountersAreRecorded() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiBusinessMetrics metrics = new AiBusinessMetrics(registry);

        metrics.fallback("key");
        metrics.fallback("user-123-secret-error");
        metrics.guardFailure();
        metrics.guardUnavailable();

        assertEquals(1.0, registry.get("xiangli.ai.fallback").tag("reason", "key").counter().count());
        assertEquals(1.0, registry.get("xiangli.ai.fallback").tag("reason", "other").counter().count());
        assertEquals(2, registry.get("xiangli.ai.fallback").meters().size());
        assertEquals(1.0, registry.get("xiangli.ai.guard.failures").counter().count());
        assertEquals(1.0, registry.get("xiangli.ai.guard.unavailable").counter().count());
    }
}
