package com.xiangli.common.filter;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;

import static org.junit.jupiter.api.Assertions.*;

class RequestIdFilterTest {
    private final RequestIdFilter filter = new RequestIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void passesSafeRequestIdToResponseAndMdcThenCleansIt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(RequestIdFilter.HEADER, "req-123.safe");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals("req-123.safe", response.getHeader(RequestIdFilter.HEADER));
        assertNull(MDC.get(RequestIdFilter.MDC_KEY));
    }

    @Test
    void generatesIdForMissingInvalidAndTooLongHeaders() throws Exception {
        for (String supplied : new String[]{null, "bad\r\nforged", "x".repeat(65)}) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            if (supplied != null) request.addHeader(RequestIdFilter.HEADER, supplied);
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, new MockFilterChain());
            String requestId = response.getHeader(RequestIdFilter.HEADER);
            assertNotNull(requestId);
            assertTrue(requestId.matches("[A-Za-z0-9._-]{1,64}"));
        }
    }

    @Test
    void requestIdIsVisibleDuringFilterChain() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res) {
                assertEquals(response.getHeader(RequestIdFilter.HEADER), MDC.get(RequestIdFilter.MDC_KEY));
            }
        };

        filter.doFilter(request, response, chain);

        assertNull(MDC.get(RequestIdFilter.MDC_KEY));
    }
}
