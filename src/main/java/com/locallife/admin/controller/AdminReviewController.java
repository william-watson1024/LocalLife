package com.locallife.admin.controller;

import com.locallife.admin.service.AdminReviewService;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台后台的评价管理。
 * <p>
 * 全量评价查询（含被隐藏的评价）+ 隐藏/恢复。隐藏不删除数据；
 * 每次状态变更后重算 {@code merchant.rating}，只统计可见评价，无可见评价时置 0.0。
 * <p>
 * keyword 本期只匹配 content（不匹配用户昵称），详见 {@link AdminReviewService} 的类注释。
 * 所有接口由 {@link AdminGuard} 校验管理员身份。
 */
@RestController
@RequestMapping("/api/admin/reviews")
@RequiredArgsConstructor
public class AdminReviewController {

    private final AdminGuard adminGuard;
    private final AdminReviewService adminReviewService;

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "评价状态不正确")
            @Max(value = 1, message = "评价状态不正确") Integer status) {}

    /**
     * 评价分页（含隐藏）：
     * merchantId / rating（1-5）/ status（0 显示 1 隐藏，空为全部）/ keyword（匹配 content）/ page / size。
     * 排序 created_at DESC、id DESC。
     */
    @GetMapping
    public R<PageResult<AdminReviewService.AdminReviewRow>> list(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) Integer rating,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        adminGuard.require();
        return R.ok(adminReviewService.list(merchantId, rating, status, keyword, page));
    }

    /**
     * 隐藏（1）/ 恢复（0）评价，返回更新后的评价行；不存在 404「评价不存在」。
     */
    @PatchMapping("/{id}/status")
    public R<AdminReviewService.AdminReviewRow> updateStatus(
            @PathVariable Long id,
            @RequestBody @Valid UpdateStatusRequest req) {
        adminGuard.require();
        return R.ok(adminReviewService.updateStatus(id, req.status()));
    }
}
