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
 * 券查询是高频只读热路径：只验 JWT，不回库查用户状态。
 * 写入口（领券）和其他业务的 GET 仍保持原来的 UserGuard 行为。
 */
class CouponQueryAuthSkipTest {

    private static final String LIST_PATTERN = "/api/coupons/templates";
    private static final String DETAIL_PATTERN = "/api/coupons/templates/{templateId}";
    private static final String MINE_PATTERN = "/api/coupons/mine";
    private static final String CLAIM_STATUS_PATTERN = "/api/coupons/seckill/claims/{claimId}";
    private static final String RECEIVE_PATTERN = "/api/coupons/{templateId}/receive";
    private static final String ORDER_MINE_PATTERN = "/api/orders/mine";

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
    @DisplayName("券中心列表只验 JWT，不查 user 表")
    void couponListSkipsUserStatusQuery() throws Exception {
        preHandle("GET", "/api/coupons/templates", LIST_PATTERN);

        verifyNoInteractions(userGuard);
    }

    @Test
    @DisplayName("券详情只验 JWT，不查 user 表")
    void couponDetailSkipsUserStatusQuery() throws Exception {
        preHandle("GET", "/api/coupons/templates/1", DETAIL_PATTERN);

        verifyNoInteractions(userGuard);
    }

    @Test
    @DisplayName("我的券只验 JWT，不查 user 表")
    void myCouponsSkipUserStatusQuery() throws Exception {
        preHandle("GET", "/api/coupons/mine", MINE_PATTERN);

        verifyNoInteractions(userGuard);
    }

    @Test
    @DisplayName("秒杀发放状态只验 JWT，不查 user 表")
    void claimStatusSkipsUserStatusQuery() throws Exception {
        preHandle("GET", "/api/coupons/seckill/claims/c1", CLAIM_STATUS_PATTERN);

        verifyNoInteractions(userGuard);
    }

    @Test
    @DisplayName("领券写入口仍然查 user 表")
    void receiveStillChecksUserStatus() throws Exception {
        preHandle("POST", "/api/coupons/1/receive", RECEIVE_PATTERN);

        verify(userGuard).check(new LoginUser(1L, "13900000001"));
    }

    @Test
    @DisplayName("非券业务的 GET 仍然查 user 表")
    void otherGetStillChecksUserStatus() throws Exception {
        preHandle("GET", "/api/orders/mine", ORDER_MINE_PATTERN);

        verify(userGuard).check(new LoginUser(1L, "13900000001"));
    }

    private void preHandle(String method, String uri, String pattern) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.addHeader("Authorization", "Bearer token");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), handler));
        verify(jwtUtil).parse("token");
    }
}
