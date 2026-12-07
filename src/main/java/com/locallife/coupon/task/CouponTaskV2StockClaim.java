package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * V2 读取阶段的 Redis 库存切分：按余量决定这一批里哪些能发、哪些记“已发完”。
 * <p>
 * Redis 不可用（余量 -1）时全量放行，由分发阶段的 DB 条件扣减兜底；
 * 余量为 0 时全部记已发完。这里只做切分，不写失败明细、不动台账。
 */
@Component
@RequiredArgsConstructor
class CouponTaskV2StockClaim {

    private final CouponTaskStockService stockService;

    /** 一批的库存切分：能发的和记“已发完”的。 */
    record Split(List<CouponTaskExcelService.Row> staged,
                 List<CouponTaskExcelService.Row> soldOut) {}

    Split claim(CouponTemplate tpl, List<CouponTaskExcelService.Row> rows) {
        List<CouponTaskExcelService.Row> staged = new ArrayList<>(rows);
        long cache = stockService.deduct(tpl.getId(), rows.size());
        if (cache != 0) {
            return new Split(staged, new ArrayList<>());
        }
        long remaining = stockService.remaining(tpl.getId());
        if (remaining > 0) {
            int canStage = (int) Math.min(remaining, rows.size());
            stockService.deduct(tpl.getId(), canStage);
            return new Split(new ArrayList<>(rows.subList(0, canStage)),
                    new ArrayList<>(rows.subList(canStage, rows.size())));
        }
        if (remaining == 0) {
            staged.clear();
            return new Split(staged, new ArrayList<>(rows));
        }
        // remaining < 0 时 Redis 不可用，按全量走 DB 兜底
        return new Split(staged, new ArrayList<>());
    }
}
