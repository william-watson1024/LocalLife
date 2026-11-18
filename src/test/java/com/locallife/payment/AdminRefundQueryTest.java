package com.locallife.payment;

import com.locallife.auth.JwtUtil;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 运维查询接口的权限：退款/对账数据不能让普通用户看到。
 * <p>
 * 业务异常统一走响应体的 code（HTTP 仍是 200），所以断言看 code 不看 status。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdminRefundQueryTest {

    @Autowired MockMvc mockMvc;
    @Autowired UserMapper userMapper;
    @Autowired JwtUtil jwtUtil;

    private final List<Long> created = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long id : created) userMapper.deleteById(id);
        created.clear();
    }

    private User newUser(int isAdmin) {
        User user = new User();
        user.setPhone("1" + (7_000_000_000L + ThreadLocalRandom.current().nextInt(1_000_000_000)));
        user.setNickname("权限测试");
        user.setPasswordHash("x");
        user.setStatus(0);
        user.setIsAdmin(isAdmin);
        userMapper.insert(user);
        created.add(user.getId());
        return user;
    }

    private String tokenOf(User user) {
        return "Bearer " + jwtUtil.generate(user.getId(), user.getPhone());
    }

    // ------------------------------------------------------------

    @Test
    @DisplayName("管理员可以查退款单")
    void adminCanListRefunds() throws Exception {
        User admin = newUser(1);

        mockMvc.perform(get("/api/payments/refunds").header("Authorization", tokenOf(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.records").isArray());
    }

    @Test
    @DisplayName("普通用户查退款单被拒")
    void normalUserIsForbidden() throws Exception {
        User normal = newUser(0);

        mockMvc.perform(get("/api/payments/refunds").header("Authorization", tokenOf(normal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("没有 token 就是未登录")
    void noTokenIsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/payments/refunds"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    @DisplayName("status 参数可以指定，size 会被夹到 100 以内")
    void statusAndSizeAreAccepted() throws Exception {
        User admin = newUser(1);

        mockMvc.perform(get("/api/payments/refunds")
                        .param("status", "0")
                        .param("page", "1")
                        .param("size", "9999")
                        .header("Authorization", tokenOf(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.size").value(100));
    }
}
