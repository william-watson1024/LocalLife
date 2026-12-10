package com.locallife.auth;

import com.locallife.common.security.AbuseGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 秒杀入口不再回库查用户状态：只验 JWT，不查 user 表。
 * 其他 C 端接口保持原来的 UserGuard 行为。
 */
class SeckillAuthSkipTest {

    private static final String SECKILL_PATTERN = "/api/coupons/{templateId}/seckill";
    private static final String RECEIVE_PATTERN = "/api/coupons/{templateId}/receive";

    private JwtUtil jwtUtil;
    private UserGuard userGuard;
    private AbuseGuard abuseGuard;
    private AuthInterceptor interceptor;
    private HandlerMethod handler;

    @BeforeEach
    void setUp() {
        jwtUtil = mock(JwtUtil.class);
        userGuard = mock(UserGuard.class);
        abuseGuard = mock(AbuseGuard.class);
        interceptor = new AuthInterceptor(jwtUtil, userGuard, abuseGuard);
        handler = mock(HandlerMethod.class);
        when(jwtUtil.parse("token")).thenReturn(new LoginUser(1L, "13900000001"));
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    @DisplayName("秒杀入口只验 JWT，不查 user 表")
    void seckillSkipsUserStatusQuery() throws Exception {
        MockHttpServletRequest request = request("POST", "/api/coupons/1/seckill", SECKILL_PATTERN);

        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), handler));

        verify(jwtUtil).parse("token");
        verifyNoInteractions(userGuard);
    }

    @Test
    @DisplayName("普通领券入口仍然查 user 表")
    void otherCouponEntryStillChecksUserStatus() throws Exception {
        MockHttpServletRequest request = request("POST", "/api/coupons/1/receive", RECEIVE_PATTERN);

        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), handler));

        verify(userGuard).check(new LoginUser(1L, "13900000001"));
    }

    private static MockHttpServletRequest request(String method, String uri, String pattern) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.addHeader("Authorization", "Bearer token");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        return request;
    }
}
