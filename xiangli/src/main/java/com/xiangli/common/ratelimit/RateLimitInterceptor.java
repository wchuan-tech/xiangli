package com.xiangli.common.ratelimit;

import com.xiangli.common.context.UserHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {
    private final SlidingWindowLimiter limiter;
    private final RateLimitProperties properties;
    private final AntPathMatcher matcher = new AntPathMatcher();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        if (!properties.isEnabled()) return true;
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        for (var rule : properties.getRules()) {
            if (!rule.methods().contains(request.getMethod()) || !matcher.match(rule.pathPattern(), path)) continue;
            String identity = identity(request, rule.key());
            long retry;
            try {
                retry = limiter.retryAfter(rule, identity, System.currentTimeMillis());
            } catch (RuntimeException e) {
                log.warn("限流 fail-open rule={} type={}", rule.name(), e.getClass().getSimpleName());
                return true;
            }
            log.debug("rule={} identity={} result={}", rule.name(), identity, retry == 0 ? "allowed" : "rejected");
            if (retry == 0) return true;
            response.setStatus(429);
            response.setHeader("Retry-After", Long.toString(retry));
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("""
                    {"success":false,"errorMsg":"操作过于频繁，请稍后再试","data":null,"total":null}""");
            return false;
        }
        return true;
    }

    private String identity(HttpServletRequest request, String key) {
        var user = UserHolder.getUser();
        if ("user".equals(key) && user != null) return "user:" + user.getId();
        String ip = request.getRemoteAddr();
        String forwarded = request.getHeader("X-Forwarded-For");
        if (properties.isTrustForwardedHeaders() && forwarded != null) {
            String first = forwarded.split(",", 2)[0].trim();
            if (!first.isEmpty()) ip = first;
        }
        String source = "ip+phone".equals(key) ? ip + "|" + request.getParameter("phone") : ip;
        try {
            return "ip:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
