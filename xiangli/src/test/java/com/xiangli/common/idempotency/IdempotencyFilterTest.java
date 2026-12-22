package com.xiangli.common.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xiangli.common.context.UserHolder;
import com.xiangli.modules.user.dto.UserDTO;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IdempotencyFilterTest {
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    static IdempotencyFilter filter(StringRedisTemplate redis) {
        var props = new IdempotencyProperties();
        props.setRules(List.of(new IdempotencyProperties.Rule("POST", "/voucher-order/*/pay")));
        return new IdempotencyFilter(redis, props, new ObjectMapper());
    }

    interface Action { void run(HttpServletResponse response) throws java.io.IOException; }

    static MockHttpServletResponse call(IdempotencyFilter filter, long userId, String path, String key,
                                        Action action) throws Exception {
        var req = new MockHttpServletRequest("POST", path);
        var res = new MockHttpServletResponse();
        if (key != null) req.addHeader("Idempotency-Key", key);
        filter.doFilter(req, res, (request, response) -> {
            var user = new UserDTO();
            user.setId(userId);
            UserHolder.saveUser(user);
            try {
                if (filter.preHandle(req, (HttpServletResponse) response, filter)) {
                    action.run((HttpServletResponse) response);
                }
            } finally {
                UserHolder.removeUser();
            }
        });
        return res;
    }

    @Test
    void missingKeyAndUnrelatedRoutesAreUntouched() throws Exception {
        assertEquals(201, call(filter(redis), 1, "/voucher-order/1/pay", null, r -> r.setStatus(201)).getStatus());
        assertEquals(201, call(filter(redis), 1, "/user/login", "bad", r -> r.setStatus(201)).getStatus());
        verifyNoInteractions(redis);
    }

    @Test
    void rejectsMalformedKeys() throws Exception {
        for (String key : List.of("", "short", "bad key!", "a".repeat(65))) {
            var response = call(filter(redis), 1, "/voucher-order/1/pay", key, r -> fail());
            assertEquals(400, response.getStatus());
            assertTrue(response.getContentAsString().contains("幂等键格式错误"));
        }
        verifyNoInteractions(redis);
    }

    @Test
    void redisFailureDoesNotChangeResponse() throws Exception {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new QueryTimeoutException("timeout"));
        var response = call(filter(redis), 1, "/voucher-order/1/pay", "retry_123", r -> r.getWriter().write("ok"));
        assertEquals("ok", response.getContentAsString());
    }
}
