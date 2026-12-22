package com.xiangli.common.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiangli.common.context.UserHolder;
import com.xiangli.common.result.Result;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

@Slf4j
@Component
@RequiredArgsConstructor
public class IdempotencyFilter extends OncePerRequestFilter implements HandlerInterceptor {
    private static final String PATH = IdempotencyFilter.class.getName() + ".path";
    private static final String CLAIM = IdempotencyFilter.class.getName() + ".claim";
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final DefaultRedisScript<String> ACQUIRE = new DefaultRedisScript<>("""
            if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then return 'ACQUIRED' end
            return redis.call('GET', KEYS[1])
            """, String.class);
    private static final DefaultRedisScript<Long> FINISH = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
            if ARGV[2] == '' then return redis.call('DEL', KEYS[1]) end
            redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final IdempotencyProperties properties;
    private final ObjectMapper mapper;
    private final AntPathMatcher matcher = new AntPathMatcher();

    private record Claim(String key, String owner) {}
    private record StoredResponse(int status, String contentType, byte[] body) {}

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!properties.isEnabled() || request.getHeader(properties.getHeaderName()) == null) return true;
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        for (var rule : properties.getRules()) {
            if (rule.method().equals(request.getMethod()) && matcher.match(rule.pathPattern(), path)) {
                request.setAttribute(PATH, path);
                return false;
            }
        }
        return true;
    }

    // Filter 在 MVC 之前包装响应，仅在认证通过后的 preHandle 中获取用户和占位。
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        String path = (String) request.getAttribute(PATH);
        var user = UserHolder.getUser();
        if (path == null || user == null) return true;
        String supplied = request.getHeader(properties.getHeaderName());
        if (!VALID.matcher(supplied).matches() || java.util.Collections.list(request.getHeaders(properties.getHeaderName())).size() != 1) {
            return reject(response, 400, "幂等键格式错误");
        }
        String key = "idem:" + user.getId() + ":" + request.getMethod() + ":" + path + ":" + supplied;
        String owner = "IN_PROGRESS|" + UUID.randomUUID();
        StoredResponse stored;
        try {
            String state = redis.execute(ACQUIRE, List.of(key), owner, Long.toString(properties.getInProgressTtl().toMillis()));
            if ("ACQUIRED".equals(state)) {
                request.setAttribute(CLAIM, new Claim(key, owner));
                return true;
            }
            stored = state.startsWith("DONE|") ? mapper.readValue(state.substring(5), StoredResponse.class) : null;
        } catch (RuntimeException | IOException e) {
            log.warn("幂等读取 fail-open type={}", e.getClass().getSimpleName());
            return true;
        }
        if (stored == null) {
            response.setHeader("Retry-After", "1");
            return reject(response, 409, "请求正在处理中，请勿重复提交");
        }
        response.setStatus(stored.status());
        response.setContentType(stored.contentType());
        response.setHeader("Idempotent-Replayed", "true");
        response.getOutputStream().write(stored.body());
        return false;
    }

    private boolean reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getOutputStream().write(mapper.writeValueAsBytes(Result.fail(message)));
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var wrapped = new ContentCachingResponseWrapper(response);
        boolean returned = false;
        try {
            chain.doFilter(request, wrapped);
            returned = true;
        } finally {
            Claim claim = (Claim) request.getAttribute(CLAIM);
            if (claim != null) finish(claim, wrapped, returned);
        }
        // 未捕获异常交给容器，不提前提交部分响应。
        wrapped.copyBodyToResponse();
    }

    private void finish(Claim claim, ContentCachingResponseWrapper response, boolean returned) {
        String payload = "";
        String type = response.getContentType();
        try {
            if (returned && response.getStatus() < 500 && type != null
                    && type.split(";", 2)[0].trim().equalsIgnoreCase("application/json")
                    && response.getContentSize() <= properties.getMaxResponseBytes()) {
                payload = "DONE|" + mapper.writeValueAsString(
                        new StoredResponse(response.getStatus(), type, response.getContentAsByteArray()));
            }
        } catch (IOException | RuntimeException e) {
            log.warn("幂等序列化失败 type={}", e.getClass().getSimpleName());
        }
        try {
            Long changed = redis.execute(FINISH, List.of(claim.key()), claim.owner(), payload,
                    Long.toString(properties.getSuccessTtl().toMillis()));
            if (!Long.valueOf(1).equals(changed)) log.warn("幂等占位已失效，跳过写回");
        } catch (RuntimeException e) {
            log.warn("幂等写回 fail-open，等待占位过期 type={}", e.getClass().getSimpleName());
        }
    }
}
