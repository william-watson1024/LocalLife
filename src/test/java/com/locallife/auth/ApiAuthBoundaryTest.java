package com.locallife.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.merchant.mapper.MerchantStaffMapper;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.annotation.DirtiesContext;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 入口层的身份边界：三套 token、账号状态、角色前缀和资源归属。
 * <p>
 * 这些规则都装配在拦截器 / Guard / Controller 之间，直接调 Service 的单测完全碰不到；
 * 这里走真实的 Spring MVC 链，只断言响应体 code，HTTP 状态恒为 200。
 * <p>
 * 每条用例随机造自己的用户/商户/管理员/订单，跑完在 {@link #cleanup()} 里删干净，不碰 seed 数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
// 本类连续跑几十秒，期间定时任务可能占用连接池；类结束后关上下文，避免影响后面的并发用例。
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApiAuthBoundaryTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired UserMapper userMapper;
    @Autowired MerchantMapper merchantMapper;
    @Autowired MerchantStaffMapper merchantStaffMapper;
    @Autowired AdminUserMapper adminUserMapper;
    @Autowired OrderMapper orderMapper;
    @Autowired OrderNoGenerator orderNoGenerator;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> merchantIds = new ArrayList<>();
    private final List<Long> staffIds = new ArrayList<>();
    private final List<Long> adminIds = new ArrayList<>();
    private final List<String> orderNos = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String orderNo : orderNos) {
            orderMapper.delete(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        }
        for (Long id : staffIds) merchantStaffMapper.deleteById(id);
        for (Long id : merchantIds) merchantMapper.deleteById(id);
        for (Long id : adminIds) adminUserMapper.deleteById(id);
        for (Long id : userIds) userMapper.deleteById(id);
        orderNos.clear();
        staffIds.clear();
        merchantIds.clear();
        adminIds.clear();
        userIds.clear();
    }

    // ------------------------------------------------------------
    // 用例
    // ------------------------------------------------------------

    @Test
    @DisplayName("C 端入口只认用户 token")
    void cEndEntryOnlyAcceptsUserToken() throws Exception {
        User user = newUser(0);
        MerchantStaff owner = newOwner();
        AdminUser admin = newAdmin(AdminUser.ROLE_SUPER);

        expectCode(mockMvc.perform(get("/api/orders/mine")), 401);
        expectCode(mockMvc.perform(get("/api/orders/mine")
                .header("Authorization", merchantToken(owner))), 401);
        expectCode(mockMvc.perform(get("/api/orders/mine")
                .header("Authorization", adminToken(admin))), 401);
        expectCode(mockMvc.perform(get("/api/orders/mine")
                .header("Authorization", userToken(user))), 0);
    }

    @Test
    @DisplayName("商户入口只认商户 token")
    void merchantEntryOnlyAcceptsMerchantToken() throws Exception {
        User user = newUser(0);
        MerchantStaff owner = newOwner();
        AdminUser admin = newAdmin(AdminUser.ROLE_SUPER);

        expectCode(mockMvc.perform(get("/api/merchant/verifications/today")), 401);
        expectCode(mockMvc.perform(get("/api/merchant/verifications/today")
                .header("Authorization", userToken(user))), 401);
        expectCode(mockMvc.perform(get("/api/merchant/verifications/today")
                .header("Authorization", adminToken(admin))), 401);
        expectCode(mockMvc.perform(get("/api/merchant/verifications/today")
                .header("Authorization", merchantToken(owner))), 0);
    }

    @Test
    @DisplayName("管理端入口只认 admin token")
    void adminEntryOnlyAcceptsAdminToken() throws Exception {
        User user = newUser(0);
        MerchantStaff owner = newOwner();
        AdminUser admin = newAdmin(AdminUser.ROLE_SUPER);

        expectCode(mockMvc.perform(get("/api/admin/auth/me")), 401);
        expectCode(mockMvc.perform(get("/api/admin/auth/me")
                .header("Authorization", userToken(user))), 401);
        expectCode(mockMvc.perform(get("/api/admin/auth/me")
                .header("Authorization", merchantToken(owner))), 401);
        expectCode(mockMvc.perform(get("/api/admin/auth/me")
                .header("Authorization", adminToken(admin))), 0);
    }

    @Test
    @DisplayName("公开入口带坏 token 也不受影响")
    void publicEntryIgnoresBadToken() throws Exception {
        expectCode(mockMvc.perform(get("/api/health")
                .header("Authorization", "Bearer not-a-token")), 0);
    }

    @Test
    @DisplayName("禁用账号的旧 token 立即失效，恢复后立即恢复")
    void disabledUserIsRejectedImmediately() throws Exception {
        User user = newUser(0);
        String token = userToken(user);

        expectCode(mockMvc.perform(get("/api/orders/mine").header("Authorization", token)), 0);

        updateUserStatus(user.getId(), 1);
        expectCode(mockMvc.perform(get("/api/orders/mine").header("Authorization", token)), 401);

        updateUserStatus(user.getId(), 0);
        expectCode(mockMvc.perform(get("/api/orders/mine").header("Authorization", token)), 0);
    }

    @Test
    @DisplayName("他人订单一律 404，本人可以正常查看")
    void otherUsersOrderIsNotFound() throws Exception {
        User owner = newUser(0);
        User stranger = newUser(0);
        Merchant merchant = newMerchant();
        Order order = newOrder(owner.getId(), merchant.getId(), Order.PAID);

        expectCode(mockMvc.perform(get("/api/orders/" + order.getOrderNo())
                .header("Authorization", userToken(stranger))), 404);
        expectCode(mockMvc.perform(get("/api/orders/" + order.getOrderNo())
                .header("Authorization", userToken(owner))), 0);
    }

    @Test
    @DisplayName("管理端角色按路径前缀放行")
    void adminRolePrefixMatrix() throws Exception {
        AdminUser operator = newAdmin(AdminUser.ROLE_OPERATOR);
        AdminUser finance = newAdmin(AdminUser.ROLE_FINANCE);
        AdminUser superAdmin = newAdmin(AdminUser.ROLE_SUPER);

        expectCode(mockMvc.perform(get("/api/admin/users")
                .header("Authorization", adminToken(operator))), 0);
        expectCode(mockMvc.perform(get("/api/admin/admins")
                .header("Authorization", adminToken(operator))), 403);
        expectCode(mockMvc.perform(get("/api/admin/users")
                .header("Authorization", adminToken(finance))), 403);
        expectCode(mockMvc.perform(get("/api/admin/recon-diffs")
                .header("Authorization", adminToken(finance))), 0);
        expectCode(mockMvc.perform(get("/api/admin/admins")
                .header("Authorization", adminToken(superAdmin))), 0);
    }

    @Test
    @DisplayName("店员只能核销和只读，店员管理是店长专属")
    void merchantRoleMatrix() throws Exception {
        Merchant merchant = newMerchant();
        MerchantStaff owner = newStaff(merchant.getId(), MerchantStaff.ROLE_OWNER);
        MerchantStaff staff = newStaff(merchant.getId(), MerchantStaff.ROLE_STAFF);

        expectCode(mockMvc.perform(get("/api/merchant/staff")
                .header("Authorization", merchantToken(owner))), 0);
        expectCode(mockMvc.perform(get("/api/merchant/staff")
                .header("Authorization", merchantToken(staff))), 403);
        expectCode(mockMvc.perform(get("/api/merchant/orders?page=1&size=1")
                .header("Authorization", merchantToken(staff))), 0);
        expectCode(mockMvc.perform(post("/api/merchant/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"123\"}")
                .header("Authorization", merchantToken(staff))), 400);
    }

    // ------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------

    private void expectCode(ResultActions actions, int code) throws Exception {
        actions.andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(code));
    }

    private User newUser(int status) {
        User user = new User();
        user.setPhone("139" + randomDigits());
        user.setNickname("入口测试用户");
        user.setPasswordHash("x");
        user.setStatus(status);
        user.setIsAdmin(0);
        userMapper.insert(user);
        userIds.add(user.getId());
        return user;
    }

    private Merchant newMerchant() {
        Merchant merchant = new Merchant();
        merchant.setName("入口测试店");
        merchant.setCategory("测试");
        merchant.setAddress("测试地址");
        merchant.setPhone("010-00000000");
        merchant.setBusinessHours("10:00-22:00");
        merchant.setStatus(1);
        merchant.setOpenStatus(1);
        merchant.setAuditStatus(Merchant.AUDIT_APPROVED);
        merchantMapper.insert(merchant);
        merchantIds.add(merchant.getId());
        return merchant;
    }

    private MerchantStaff newOwner() {
        Merchant merchant = newMerchant();
        return newStaff(merchant.getId(), MerchantStaff.ROLE_OWNER);
    }

    private MerchantStaff newStaff(Long merchantId, int role) {
        MerchantStaff staff = new MerchantStaff();
        staff.setMerchantId(merchantId);
        staff.setPhone("138" + randomDigits());
        staff.setName("入口测试员工");
        staff.setRole(role);
        staff.setPasswordHash("x");
        staff.setStatus(MerchantStaff.ENABLED);
        merchantStaffMapper.insert(staff);
        staffIds.add(staff.getId());
        return staff;
    }

    private AdminUser newAdmin(int role) {
        AdminUser admin = new AdminUser();
        admin.setUsername("it_" + UUID.randomUUID().toString().substring(0, 8));
        admin.setPasswordHash("x");
        admin.setName("入口测试管理员");
        admin.setRole(role);
        admin.setStatus(AdminUser.STATUS_ENABLED);
        adminUserMapper.insert(admin);
        adminIds.add(admin.getId());
        return admin;
    }

    private Order newOrder(Long userId, Long merchantId, int status) {
        Order order = new Order();
        order.setOrderNo(orderNoGenerator.next(userId));
        order.setUserId(userId);
        order.setMerchantId(merchantId);
        order.setProductId(1L);
        order.setProductTitle("入口测试套餐");
        order.setQuantity(1);
        order.setOriginalAmount(new BigDecimal("10.00"));
        order.setDiscountAmount(BigDecimal.ZERO);
        order.setPayAmount(new BigDecimal("10.00"));
        order.setStatus(status);
        order.setPayDeadline(LocalDateTime.now().plusMinutes(15));
        orderMapper.insert(order);
        orderNos.add(order.getOrderNo());
        return order;
    }

    private void updateUserStatus(Long userId, int status) {
        User patch = new User();
        patch.setId(userId);
        patch.setStatus(status);
        userMapper.updateById(patch);
    }

    private String userToken(User user) {
        return "Bearer " + jwtUtil.generate(user.getId(), user.getPhone());
    }

    private String merchantToken(MerchantStaff staff) {
        return "Bearer " + jwtUtil.generateMerchant(
                staff.getId(), staff.getMerchantId(), staff.getPhone());
    }

    private String adminToken(AdminUser admin) {
        return "Bearer " + jwtUtil.generateAdmin(admin.getId(), admin.getUsername());
    }

    private static String randomDigits() {
        return String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }
}
