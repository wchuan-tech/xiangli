package com.xiangli.infrastructure.metrics;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "xiangli.metrics.business")
public class BusinessMetricsProperties {
    private boolean enabled = true;
    private long refreshMillis = 20_000;
    private long dailyTokenBudget = 1_000_000;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public long getRefreshMillis() { return refreshMillis; }
    public void setRefreshMillis(long refreshMillis) { this.refreshMillis = refreshMillis; }
    public long getDailyTokenBudget() { return dailyTokenBudget; }
    public void setDailyTokenBudget(long dailyTokenBudget) { this.dailyTokenBudget = dailyTokenBudget; }
}
