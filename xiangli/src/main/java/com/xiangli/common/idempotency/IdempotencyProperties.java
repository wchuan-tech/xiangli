package com.xiangli.common.idempotency;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@Data
@ConfigurationProperties(prefix = "xiangli.idempotency")
public class IdempotencyProperties {
    private boolean enabled = true;
    private String headerName = "Idempotency-Key";
    private Duration successTtl = Duration.ofHours(24);
    private Duration inProgressTtl = Duration.ofSeconds(60);
    private int maxResponseBytes = 65536;
    private List<Rule> rules = List.of();

    public record Rule(String method, String pathPattern) {}
}
