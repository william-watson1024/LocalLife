package com.locallife.payment;

import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.auth.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 管理端退款查询接口的权限：走 {@code /api/admin/refunds}，只认 admin_user 签发的
 * type=admin token，并按角色前缀放行（SUPER 全放行，FINANCE 可查退款）。
 * <p>
 * 业务异常统一走响应体的 code（HTTP 仍是 200），所以断言看 code 不看 status。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdminRefundQueryTest {

    @Autowired MockMvc mockMvc;
    @Autowired AdminUserMapper adminUserMapper;
    @Autowired JwtUtil jwtUtil;

    private final List<Long> created = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long id : created) adminUserMapper.deleteById(id);
        created.clear();
    }

    private AdminUser newAdmin(int role) {
        AdminUser admin = new AdminUser();
        admin.setUsername("it_" + UUID.randomUUID().toString().substring(0, 8));
        admin.setPasswordHash("x");
        admin.setName("权限测试");
        admin.setRole(role);
        admin.setStatus(AdminUser.STATUS_ENABLED);
        adminUserMapper.insert(admin);
        created.add(admin.getId());
        return admin;
    }

    private String tokenOf(AdminUser admin) {
        return "Bearer " + jwtUtil.generateAdmin(admin.getId(), admin.getUsername());
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("超级管理员可以查退款单")
    void adminCanListRefunds() throws Exception {
        AdminUser admin = newAdmin(AdminUser.ROLE_SUPER);

        mockMvc.perform(get("/api/admin/refunds").header("Authorization", tokenOf(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.records").isArray());
    }

    @Test
    @DisplayName("财务角色可以查退款单")
    void financeCanListRefunds() throws Exception {
        AdminUser finance = newAdmin(AdminUser.ROLE_FINANCE);

        mockMvc.perform(get("/api/admin/refunds").header("Authorization", tokenOf(finance)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.records").isArray());
    }

    @Test
    @DisplayName("C 端用户 token 不能冒充管理员")
    void userTokenIsRejected() throws Exception {
        String userToken = "Bearer " + jwtUtil.generate(70_000_001L, "17000000001");

        mockMvc.perform(get("/api/admin/refunds").header("Authorization", userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    @DisplayName("没有 token 就是未登录")
    void noTokenIsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/admin/refunds"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    @DisplayName("status 参数可以指定，size 会被夹到 100 以内")
    void statusAndSizeAreAccepted() throws Exception {
        AdminUser admin = newAdmin(AdminUser.ROLE_SUPER);

        mockMvc.perform(get("/api/admin/refunds")
                        .param("status", "0")
                        .param("page", "1")
                        .param("size", "9999")
                        .header("Authorization", tokenOf(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.size").value(100));
    }
}
