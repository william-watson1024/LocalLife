package com.locallife.payment.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.payment.entity.ReconDiff;
import com.locallife.payment.service.ReconQueryService;
import com.locallife.payment.service.ReconService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 平台后台对账差异：只读列表 + 人工标记，不自动修数据。
 * <p>
 * 对账任务负责把渠道账单和本地流水比出来（见 {@link ReconService#compare}），
 * 这里只提供人看和人工结案的入口。标记只改 {@code recon_diff.status}，
 * 不会改订单、支付流水或退款单。
 */
@RestController
@RequestMapping("/api/admin/recon-diffs")
@RequiredArgsConstructor
public class AdminReconController {

    private final AdminGuard adminGuard;
    private final ReconQueryService reconQueryService;

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 1, message = "只能标记为已处理或已忽略")
            @Max(value = 2, message = "只能标记为已处理或已忽略") Integer status) {}

    /** 列表：status 0待处理/1已处理/2忽略，billDate 可选（yyyy-MM-dd）；按 id DESC。 */
    @GetMapping
    public R<PageResult<ReconDiff>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate billDate,
            PageQuery page) {
        adminGuard.require();
        return R.ok(reconQueryService.adminList(status, billDate, page));
    }

    /** 人工标记：只允许待处理 -> 已处理/忽略；重复处理返回 BIZ_ERROR。 */
    @PatchMapping("/{id}/status")
    public R<ReconDiff> updateStatus(@PathVariable Long id,
                                     @RequestBody @Valid UpdateStatusRequest req) {
        adminGuard.require();
        return R.ok(reconQueryService.markStatus(id, req.status()));
    }
}
