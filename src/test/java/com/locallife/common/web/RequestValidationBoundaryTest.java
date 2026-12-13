package com.locallife.common.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.admin.entity.AdminOperationLog;
import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminOperationLogMapper;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.auth.JwtUtil;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 请求参数校验与 HTTP 映射边界。
 * <p>
 * 这里只覆盖「进入 Controller 之前」和「Controller 到统一响应体之间」的规则：
 * Bean Validation、Jackson 反序列化、路径变量类型转换、错误码/文案映射。这些行为只在经过
 * Spring MVC 时成立，直接调 Service 的单测看不到；同时刻意不重复已有的三端 token 401/角色 403
 * 矩阵（{@code ApiAuthBoundaryTest}）和统一响应体契约（{@code ApiContractTest}）。
 * <p>
 * 每条用例随机造自己的用户/管理员，跑完删干净，不读写 seed 数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
// 同 ApiContractTest：类结束后主动关上下文，避免长上下文里的定时任务影响后续用例。
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RequestValidationBoundaryTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserMapper userMapper;
    @Autowired AdminUserMapper adminUserMapper;
    @Autowired AdminOperationLogMapper adminOperationLogMapper;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> adminIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long id : adminIds) {
            // 管理端写请求会被审计拦截器记一条失败日志，按本次创建的管理员一并清掉。
            adminOperationLogMapper.delete(
                    new LambdaQueryWrapper<AdminOperationLog>().eq(AdminOperationLog::getAdminId, id));
            adminUserMapper.deleteById(id);
        }
        for (Long id : userIds) userMapper.deleteById(id);
        adminIds.clear();
        userIds.clear();
    }

    // ------------------------------------------------------------
    // 下单
    // ------------------------------------------------------------

    @Test
    @DisplayName("下单：productId 必填，requestId 不能超过 64 字符")
    void orderCreateRejectsMissingProductIdAndOverlongRequestId() throws Exception {
        User user = newUser();

        expect(mockMvc.perform(post("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"quantity\":1}")
                .header("Authorization", userToken(user))), 400, "缺少商品");

        expect(mockMvc.perform(post("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"productId\":1,\"quantity\":1,\"requestId\":\""
                        + "r".repeat(65) + "\"}")
                .header("Authorization", userToken(user))), 400, "幂等键过长");
    }

    @Test
    @DisplayName("下单：quantity 不是数字时按请求体不可读返回参数错误")
    void orderCreateRejectsNonNumericQuantity() throws Exception {
        User user = newUser();

        expect(mockMvc.perform(post("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"productId\":1,\"quantity\":\"many\"}")
                .header("Authorization", userToken(user))), 400, "请求体格式不正确");
    }

    // ------------------------------------------------------------
    // 退款申请
    // ------------------------------------------------------------

    @Test
    @DisplayName("退款：reasonCode 不在四个枚举内返回参数错误")
    void refundRejectsUnknownReasonCode() throws Exception {
        User user = newUser();

        expect(mockMvc.perform(post("/api/orders/NO202612099999999/refund")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reasonCode\":\"QUALITY\"}")
                .header("Authorization", userToken(user))), 400, "退款原因不正确");
    }

    @Test
    @DisplayName("退款：reasonText 超过 200 字返回参数错误")
    void refundRejectsOverlongReasonText() throws Exception {
        User user = newUser();

        expect(mockMvc.perform(post("/api/orders/NO202612099999999/refund")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reasonCode\":\"OTHER\",\"reasonText\":\""
                        + "x".repeat(201) + "\"}")
                .header("Authorization", userToken(user))), 400, "退款说明不能超过 200 字");
    }

    @Test
    @DisplayName("退款：空/不存在的 orderNo 按实际分支落到 405/404")
    void refundOrderNoEdgeCasesFollowActualMapping() throws Exception {
        User user = newUser();

        // 空路径段被归一化成 /api/orders/refund，命中的是 GET 订单详情映射，POST 得到 405；
        // 这里锁的是当前真实映射行为，不臆造「空单号一定 404」。
        expect(mockMvc.perform(post("/api/orders//refund")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reasonCode\":\"NOT_WANT\"}")
                .header("Authorization", userToken(user))), 405, "请求方法不支持");

        // 路径段是空白字符时映射命中，但按 user_id + order_no 查不到订单。
        expect(mockMvc.perform(post("/api/orders/%20/refund")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reasonCode\":\"NOT_WANT\"}")
                .header("Authorization", userToken(user))), 404, "订单不存在");

        // 普通不存在的单号同样返回「订单不存在」，不区分单号是否存在。
        expect(mockMvc.perform(post("/api/orders/NO202612099999999/refund")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reasonCode\":\"NOT_WANT\"}")
                .header("Authorization", userToken(user))), 404, "订单不存在");
    }

    // ------------------------------------------------------------
    // 管理端创建管理员
    // ------------------------------------------------------------

    @Test
    @DisplayName("管理端创建管理员：username 少于 3 位返回参数错误")
    void adminCreateRejectsShortUsername() throws Exception {
        AdminUser superAdmin = newSuperAdmin();

        expect(mockMvc.perform(post("/api/admin/admins")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"ab\",\"password\":\"secret1\",\"name\":\"测试\",\"role\":2}")
                .header("Authorization", adminToken(superAdmin))), 400, "账号长度为 3-32 位");
    }

    @Test
    @DisplayName("管理端创建管理员：role 超出 1-3 返回参数错误")
    void adminCreateRejectsInvalidRole() throws Exception {
        AdminUser superAdmin = newSuperAdmin();

        expect(mockMvc.perform(post("/api/admin/admins")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"vb_role\",\"password\":\"secret1\",\"name\":\"测试\",\"role\":4}")
                .header("Authorization", adminToken(superAdmin))), 400, "角色不正确");
    }

    @Test
    @DisplayName("管理端创建管理员：password 少于 6 位返回参数错误")
    void adminCreateRejectsShortPassword() throws Exception {
        AdminUser superAdmin = newSuperAdmin();

        expect(mockMvc.perform(post("/api/admin/admins")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"vb_pwd\",\"password\":\"12345\",\"name\":\"测试\",\"role\":2}")
                .header("Authorization", adminToken(superAdmin))), 400, "密码长度为 6-32 位");
    }

    // ------------------------------------------------------------
    // 优惠券入口
    // ------------------------------------------------------------

    @Test
    @DisplayName("券详情：非数字与非正 templateId 都是参数错误，不是 404")
    void couponDetailRejectsMalformedTemplateId() throws Exception {
        User user = newUser();

        expect(mockMvc.perform(get("/api/coupons/templates/abc")
                .header("Authorization", userToken(user))), 400, "无效的优惠券编号");
        expect(mockMvc.perform(get("/api/coupons/templates/0")
                .header("Authorization", userToken(user))), 400, "无效的优惠券编号");
    }

    @Test
    @DisplayName("券详情：不存在的 templateId 映射成 404")
    void couponDetailMissingTemplateIsNotFound() throws Exception {
        User user = newUser();

        // Long.MAX_VALUE 不可能出现在 coupon_template，避免依赖 seed 里某个 id 恰好不存在。
        expect(mockMvc.perform(get("/api/coupons/templates/" + Long.MAX_VALUE)
                .header("Authorization", userToken(user))), 404, "秒杀活动不存在");
    }

    @Test
    @DisplayName("领券：路径变量不是数字时由全局异常处理器映射成参数错误")
    void couponReceiveRejectsNonNumericTemplateId() throws Exception {
        User user = newUser();

        expect(mockMvc.perform(post("/api/coupons/abc/receive")
                .header("Authorization", userToken(user))), 400, "参数格式不正确");
    }

    // ------------------------------------------------------------
    // 购物车报价
    // ------------------------------------------------------------

    @Test
    @DisplayName("购物车报价：items 为空返回参数错误")
    void cartQuoteRejectsEmptyItems() throws Exception {
        User user = newUser();

        expect(mockMvc.perform(post("/api/orders/cart/quote")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"merchantId\":1,\"items\":[]}")
                .header("Authorization", userToken(user))), 400, "请选择商品");
    }

    // ------------------------------------------------------------
    // 夹具与断言
    // ------------------------------------------------------------

    private void expect(ResultActions actions, int code, String message) throws Exception {
        actions.andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").value(message));
    }

    private User newUser() {
        User user = new User();
        user.setPhone("139" + randomDigits());
        user.setNickname("校验边界测试用户");
        user.setPasswordHash("x");
        user.setStatus(0);
        user.setIsAdmin(0);
        userMapper.insert(user);
        userIds.add(user.getId());
        return user;
    }

    private AdminUser newSuperAdmin() {
        AdminUser admin = new AdminUser();
        admin.setUsername("vb_" + UUID.randomUUID().toString().substring(0, 8));
        admin.setPasswordHash("x");
        admin.setName("校验边界测试管理员");
        admin.setRole(AdminUser.ROLE_SUPER);
        admin.setStatus(AdminUser.STATUS_ENABLED);
        adminUserMapper.insert(admin);
        adminIds.add(admin.getId());
        return admin;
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
