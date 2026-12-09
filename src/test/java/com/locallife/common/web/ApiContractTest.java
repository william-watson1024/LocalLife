package com.locallife.common.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.auth.JwtUtil;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderNoGenerator;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.annotation.DirtiesContext;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP 入口的协议契约：统一响应体、客户端错误码、参数绑定、traceId 和字段边界。
 * <p>
 * 这些行为只在经过 Spring MVC 时成立，Service 单测直接拿返回值或异常，看不到 body code、
 * 参数绑定失败、Jackson 序列化这些差异。用例只锁 HTTP 层独有的规则，不重复业务分支。
 */
@SpringBootTest
@AutoConfigureMockMvc
// 同 ApiAuthBoundaryTest：长上下文里的定时任务会抢连接，跑完主动关掉。
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApiContractTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserMapper userMapper;
    @Autowired AdminUserMapper adminUserMapper;
    @Autowired OrderMapper orderMapper;
    @Autowired OrderNoGenerator orderNoGenerator;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> adminIds = new ArrayList<>();
    private final List<String> orderNos = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String orderNo : orderNos) {
            orderMapper.delete(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        }
        for (Long id : adminIds) adminUserMapper.deleteById(id);
        for (Long id : userIds) userMapper.deleteById(id);
        orderNos.clear();
        adminIds.clear();
        userIds.clear();
    }

    @Test
    @DisplayName("未知路径返回 404，而不是系统错误")
    void unknownRouteReturnsNotFound() throws Exception {
        mockMvc.perform(get("/api/does-not-exist"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    @DisplayName("方法不支持返回 405")
    void wrongMethodReturnsMethodNotAllowed() throws Exception {
        mockMvc.perform(delete("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(405));
    }

    @Test
    @DisplayName("坏 JSON 返回参数错误")
    void malformedJsonReturnsParamError() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("Content-Type 不支持返回参数错误")
    void wrongContentTypeReturnsParamError() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("{\"phone\":\"x\",\"password\":\"y\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("字段校验失败返回参数错误")
    void validationFailureReturnsParamError() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("查询参数类型不匹配返回参数错误")
    void queryParamTypeMismatchReturnsParamError() throws Exception {
        User user = newUser();

        mockMvc.perform(get("/api/orders/mine")
                        .param("status", "abc")
                        .header("Authorization", userToken(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("分页非法值被钳制，不报错")
    void paginationIsClamped() throws Exception {
        User user = newUser();

        mockMvc.perform(get("/api/orders/mine")
                        .param("page", "abc")
                        .param("size", "999")
                        .header("Authorization", userToken(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(100));
    }

    @Test
    @DisplayName("traceId 从请求头透传到响应头和 body")
    void traceIdIsPropagated() throws Exception {
        mockMvc.perform(get("/api/health").header("X-Trace-Id", "it-trace-123"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", "it-trace-123"))
                .andExpect(jsonPath("$.traceId").value("it-trace-123"));
    }

    @Test
    @DisplayName("没有 traceId 时生成 16 位十六进制")
    void traceIdIsGeneratedWhenMissing() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{16}")));
    }

    @Test
    @DisplayName("管理端用户列表不返回密码哈希，手机号脱敏")
    void adminUserListDoesNotLeakPasswordHash() throws Exception {
        User user = newUser();
        AdminUser admin = newAdmin(AdminUser.ROLE_SUPER);

        mockMvc.perform(get("/api/admin/users")
                        .param("keyword", user.getPhone())
                        .header("Authorization", adminToken(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.records[0].phoneMasked").exists())
                .andExpect(jsonPath("$.data.records[0].passwordHash").doesNotExist());
    }

    @Test
    @DisplayName("订单响应把雪花 ID 写成字符串，内部字段不外泄")
    void orderResponseHidesInternalFields() throws Exception {
        User user = newUser();
        newOrder(user.getId());

        mockMvc.perform(get("/api/orders/mine")
                        .header("Authorization", userToken(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.records[0].id").isString())
                .andExpect(jsonPath("$.data.records[0].requestId").doesNotExist())
                .andExpect(jsonPath("$.data.records[0].itemsJson").doesNotExist());
    }

    @Test
    @DisplayName("支付回调验签失败返回 HTTP 500 + FAIL，让渠道重试")
    void callbackBadSignatureReturnsHttp500() throws Exception {
        mockMvc.perform(post("/api/payments/callback/MOCK")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("FAIL"));
    }

    @Test
    @DisplayName("支付回调未知渠道返回 HTTP 500 + FAIL")
    void callbackUnknownChannelReturnsHttp500() throws Exception {
        mockMvc.perform(post("/api/payments/callback/UNKNOWN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("FAIL"));
    }

    // ------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------

    private User newUser() {
        User user = new User();
        user.setPhone("139" + randomDigits());
        user.setNickname("契约测试用户");
        user.setPasswordHash("x");
        user.setStatus(0);
        user.setIsAdmin(0);
        userMapper.insert(user);
        userIds.add(user.getId());
        return user;
    }

    private AdminUser newAdmin(int role) {
        AdminUser admin = new AdminUser();
        admin.setUsername("ct_" + UUID.randomUUID().toString().substring(0, 8));
        admin.setPasswordHash("x");
        admin.setName("契约测试管理员");
        admin.setRole(role);
        admin.setStatus(AdminUser.STATUS_ENABLED);
        adminUserMapper.insert(admin);
        adminIds.add(admin.getId());
        return admin;
    }

    private Order newOrder(Long userId) {
        Order order = new Order();
        order.setOrderNo(orderNoGenerator.next(userId));
        order.setUserId(userId);
        order.setMerchantId(1L);
        order.setProductId(1L);
        order.setProductTitle("契约测试套餐");
        order.setQuantity(1);
        order.setOriginalAmount(new BigDecimal("10.00"));
        order.setDiscountAmount(BigDecimal.ZERO);
        order.setPayAmount(new BigDecimal("10.00"));
        order.setStatus(Order.WAIT_PAY);
        order.setPayDeadline(LocalDateTime.now().plusMinutes(15));
        orderMapper.insert(order);
        orderNos.add(order.getOrderNo());
        return order;
    }

    private String userToken(User user) {
        return "Bearer " + jwtUtil.generate(user.getId(), user.getPhone());
    }

    private String adminToken(AdminUser admin) {
        return "Bearer " + jwtUtil.generateAdmin(admin.getId(), admin.getUsername());
    }

    private static String randomDigits() {
        return String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }
}
