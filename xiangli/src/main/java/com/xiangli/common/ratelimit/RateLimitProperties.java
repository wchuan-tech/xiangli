package com.xiangli.common.ratelimit;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@Data
@ConfigurationProperties(prefix = "xiangli.rate-limit")
public class RateLimitProperties {
    private boolean enabled = true;
    private boolean trustForwardedHeaders;
    private List<Rule> rules = List.of();

    public record Rule(String name, List<String> methods, String pathPattern, int limit, Duration window, String key) {}
}
