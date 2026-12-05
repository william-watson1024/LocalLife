package com.locallife.admin.controller;

import com.locallife.admin.service.AdminDashboardService;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端首页看板。
 * <p>
 * 只读聚合接口，路径在 {@code /api/admin/**} 下，由 {@link AdminGuard} 校验管理员身份。
 * 返回四块：累计 totals、今日 today、趋势 trend、最近订单 recentOrders。
 * 数据全部来自默认库的订单/核销读模型与单表，不扫 {@code orders} 分片；
 * 具体口径见 {@link AdminDashboardService}。
 */
@RestController
@RequestMapping("/api/admin/dashboard")
@RequiredArgsConstructor
public class AdminDashboardController {

    private final AdminGuard adminGuard;
    private final AdminDashboardService dashboardService;

    /**
     * @param days 趋势窗口，只允许 7 或 30，默认 7；非法值返回 PARAM_ERROR。
     *             该参数只影响 trend，totals 是平台累计口径、today 是今日自然日口径。
     */
    @GetMapping
    public R<AdminDashboardService.Dashboard> dashboard(
            @RequestParam(required = false, defaultValue = "7") Integer days) {
        adminGuard.require();
        return R.ok(dashboardService.dashboard(days));
    }
}
