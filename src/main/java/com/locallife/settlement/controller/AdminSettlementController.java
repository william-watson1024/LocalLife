package com.locallife.settlement.controller;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.service.AdminSettlementQueryService;
import com.locallife.settlement.service.MerchantSettlementService;
import com.locallife.settlement.service.SettlementPayoutService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 平台后台结算账单的操作入口：列表、手动补生成、人工标记已打款（单条/批量）。
 * <p>
 * 只做记账，不接真实分账/打款：标「已打款」只改 status 和 paid_at，
 * 不调用支付渠道、不产生资金流水。
 * <p>
 * 导出有两条路径，按用例拆到独立 controller，但共用同一个路径前缀，对外路由不变：
 * <ul>
 *   <li>{@link AdminSettlementExportController}：{@code GET /export} 同步导出（保留兼容）；</li>
 *   <li>{@link AdminSettlementExportTaskController}：{@code POST /export-tasks} 等异步任务接口。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/admin/settlements")
@RequiredArgsConstructor
public class AdminSettlementController {

    public record PayBatchReq(List<Long> ids) {}

    private final AdminGuard adminGuard;
    private final AdminSettlementQueryService settlementQueryService;
    private final MerchantSettlementService settlementService;
    private final SettlementPayoutService payoutService;

    /** 账单列表：merchantId / status（0待打款 1已打款）/ date（结算日 yyyy-MM-dd）均可选。 */
    @GetMapping
    public R<PageResult<AdminSettlementQueryService.AdminSettlementRow>> list(
            @RequestParam(required = false) Long merchantId,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate date,
            PageQuery page) {
        adminGuard.require();
        return R.ok(settlementQueryService.adminList(merchantId, status, date, page));
    }

    /**
     * 手动补生成指定结算日的账单，便于历史补账与验收。
     * 不传 date 默认昨天；已存在的账单（含已打款）跳过，不会被覆盖。
     */
    @PostMapping("/generate")
    public R<MerchantSettlementService.GenerateResult> generate(
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate date) {
        adminGuard.require();
        LocalDate periodDate = date == null ? LocalDate.now().minusDays(1) : date;
        return R.ok(settlementService.generateFor(periodDate));
    }

    /**
     * 标记已打款：条件更新 0 → 1 并写 paid_at；账单不存在或已打款时返回 BIZ_ERROR。
     * 不做真实资金划转。
     */
    @PostMapping("/{id}/pay")
    public R<MerchantSettlement> pay(@PathVariable Long id) {
        adminGuard.require();
        return R.ok(payoutService.pay(id));
    }

    /**
     * 批量标记已打款：body {@code {"ids":[1,2,3]}}，去重后 1–200 条。
     * <p>
     * 只更新 status = 0 的账单，已打款或不存在的 id 计入 skipped，不会让整批失败；
     * 返回 {@code {paid, skipped}}。不做真实资金划转。
     */
    @PostMapping("/pay-batch")
    public R<SettlementPayoutService.PayBatchResult> payBatch(
            @RequestBody(required = false) PayBatchReq req) {
        adminGuard.require();
        return R.ok(payoutService.payBatch(req == null ? null : req.ids()));
    }
}
