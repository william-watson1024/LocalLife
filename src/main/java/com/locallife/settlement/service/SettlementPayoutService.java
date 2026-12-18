package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 结算账单的打款状态记录：单条 / 批量把人工作业结果标成「已打款」。
 * <p>
 * 只做记账，不做真实分账/打款：不调用支付渠道、不产生资金流水。状态更新一律带
 * {@code status = 0} 前置条件，重复点击、账单不存在或已打款时受影响行为 0，
 * 不会把已打款的 {@code paid_at} 覆盖掉。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SettlementPayoutService {

    /** 批量打款一次最多处理的账单数，避免一条 SQL 的 IN 列表过长。 */
    private static final int MAX_BATCH_PAY = 200;

    private final MerchantSettlementMapper settlementMapper;

    /** 批量打款结果：本次真正改成已打款的条数 / 已打款或不存在而跳过的条数。 */
    public record PayBatchResult(int paid, int skipped) {}

    /**
     * 标记已打款：只做记录，不触发真实资金划转。
     * <p>
     * 条件更新 {@code id + status = 0}；重复点击、账单不存在或已打款时受影响行为 0，
     * 返回 BIZ_ERROR，而不是把已打款的 paid_at 覆盖掉。id 为空按参数错误拒绝；
     * 更新后回读失败抛 SYSTEM_ERROR 并随事务回滚，避免“接口报错但账单已打款”。
     */
    @Transactional
    public MerchantSettlement pay(Long id) {
        if (id == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "账单 id 不能为空");
        }
        LocalDateTime now = LocalDateTime.now();
        int affected = settlementMapper.update(null, new LambdaUpdateWrapper<MerchantSettlement>()
                .eq(MerchantSettlement::getId, id)
                .eq(MerchantSettlement::getStatus, MerchantSettlement.STATUS_UNPAID)
                .set(MerchantSettlement::getStatus, MerchantSettlement.STATUS_PAID)
                .set(MerchantSettlement::getPaidAt, now)
                .set(MerchantSettlement::getUpdatedAt, now));
        if (affected == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "账单不存在或已打款");
        }
        MerchantSettlement paid = settlementMapper.selectById(id);
        if (paid == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "账单状态回读失败");
        }
        return paid;
    }

    /**
     * 批量标记已打款：一条带 {@code status = 0} 条件的 UPDATE 完成，天然按行跳过
     * 已打款或不存在的账单，不会因为其中几条已打款而让整批失败。
     * <p>
     * ids 先做非空校验和去重；去重后 1–200 条。返回本次实际改成的条数和跳过条数，
     * 两者之和等于去重后的 id 数。不做真实资金划转，只记录状态与 paid_at。
     *
     * @throws BizException ids 为空、含 null 或去重后超过 200 条时，整批拒绝
     */
    @Transactional
    public PayBatchResult payBatch(List<Long> ids) {
        List<Long> distinct = distinctBatchIds(ids);
        LocalDateTime now = LocalDateTime.now();
        int paid = settlementMapper.update(null, new LambdaUpdateWrapper<MerchantSettlement>()
                .in(MerchantSettlement::getId, distinct)
                .eq(MerchantSettlement::getStatus, MerchantSettlement.STATUS_UNPAID)
                .set(MerchantSettlement::getStatus, MerchantSettlement.STATUS_PAID)
                .set(MerchantSettlement::getPaidAt, now)
                .set(MerchantSettlement::getUpdatedAt, now));
        if (paid < 0 || paid > distinct.size()) {
            // Mapper 影响行数越界说明状态已不可信；随事务回滚，不能按原样算术返回
            throw new BizException(ResultCode.SYSTEM_ERROR,
                    "批量打款影响行数异常: paid=" + paid + " ids=" + distinct.size());
        }
        int skipped = distinct.size() - paid;
        log.info("[结算] 批量打款 ids={} 去重后={} paid={} skipped={}",
                ids.size(), distinct.size(), paid, skipped);
        return new PayBatchResult(paid, skipped);
    }

    private List<Long> distinctBatchIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择要打款的账单");
        }
        if (ids.stream().anyMatch(Objects::isNull)) {
            throw new BizException(ResultCode.PARAM_ERROR, "账单 id 不能为空");
        }
        List<Long> distinct = ids.stream().distinct().toList();
        if (distinct.size() > MAX_BATCH_PAY) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "单次最多批量打款 " + MAX_BATCH_PAY + " 条账单");
        }
        return distinct;
    }
}
