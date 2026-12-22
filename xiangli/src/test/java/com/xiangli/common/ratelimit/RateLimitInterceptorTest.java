package com.xiangli.common.ratelimit;

import com.xiangli.common.context.UserHolder;
import com.xiangli.modules.user.dto.UserDTO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RateLimitInterceptorTest {
    final SlidingWindowLimiter limiter = mock(SlidingWindowLimiter.class);
    final RateLimitProperties properties = new RateLimitProperties();
    final RateLimitInterceptor interceptor = new RateLimitInterceptor(limiter, properties);
    final MockHttpServletResponse response = new MockHttpServletResponse();
    final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/ai/chat");

    RateLimitInterceptorTest() {
        properties.setRules(List.of(new RateLimitProperties.Rule("ai-chat", List.of("POST"),
                "/ai/chat", 2, Duration.ofSeconds(60), "user")));
    }

    @AfterEach
    void cleanup() {
        UserHolder.removeUser();
    }

    @Test
    void disabledUnmatchedAndReadRequestsSkipRedis() throws Exception {
        properties.setEnabled(false);
        assertTrue(interceptor.preHandle(request, response, this));
        properties.setEnabled(true);
        assertTrue(interceptor.preHandle(new MockHttpServletRequest("GET", "/ai/chat"), response, this));
        assertTrue(interceptor.preHandle(new MockHttpServletRequest("POST", "/ai/blog/draft"), response, this));
        verifyNoInteractions(limiter);
    }

    @Test
    void anonymousChatLimitedButRedisFailurePassesThrough() throws Exception {
        when(limiter.retryAfter(any(), startsWith("ip:"), anyLong()))
                .thenThrow(new QueryTimeoutException("timeout")).thenReturn(7L);
        assertTrue(interceptor.preHandle(request, response, this));
        assertFalse(interceptor.preHandle(request, response, this));
        assertEquals(429, response.getStatus());
        assertEquals("7", response.getHeader("Retry-After"));
        assertTrue(response.getContentAsString().contains("操作过于频繁，请稍后再试"));
    }

    @Test
    void loggedInUsersUseSeparateBuckets() throws Exception {
        for (long id : List.of(1L, 2L)) {
            var user = new UserDTO();
            user.setId(id);
            UserHolder.saveUser(user);
            assertTrue(interceptor.preHandle(request, response, this));
            verify(limiter).retryAfter(any(), eq("user:" + id), anyLong());
        }
    }
}
