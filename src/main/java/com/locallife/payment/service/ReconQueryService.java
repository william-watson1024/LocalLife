package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.payment.entity.ReconDiff;
import com.locallife.payment.mapper.ReconDiffMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/**
 * 平台后台的对账差异查询与人工结案。
 * <p>
 * 只读列表 + 人工标记，不自动修订单/流水；比对与落库见 {@link ReconService}。
 */
@Service
@RequiredArgsConstructor
public class ReconQueryService {

    private final ReconDiffMapper diffMapper;

    /**
     * 平台后台差异列表：status 为空表示全部，billDate 为空不按账单日过滤。
     * 过滤条件全部在分页之前下推，按 id DESC（新差异在前）。
     */
    public PageResult<ReconDiff> adminList(Integer status, LocalDate billDate, PageQuery query) {
        if (status != null && status != ReconDiff.WAIT
                && status != ReconDiff.HANDLED && status != ReconDiff.IGNORED) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
        return PageResult.of(diffMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<ReconDiff>()
                        .eq(status != null, ReconDiff::getStatus, status)
                        .eq(billDate != null, ReconDiff::getBillDate, billDate)
                        .orderByDesc(ReconDiff::getId)));
    }

    /**
     * 人工标记差异：只允许待处理（status=0）改成已处理/已忽略。
     * <p>
     * 条件里同时带 id 和 status=0：重复点击、或差异已被别人处理时受影响行数为 0，
     * 不会把「已处理」覆盖成「已忽略」。这里只改标记，不自动修订单/流水。
     * <p>
     * 加事务是为了让「更新」和「回读」在同一个事务里：更新拿到的行锁会一直持有到提交，
     * 并发删除必须等我们提交后才能执行，因此回读不会读到 null（否则会回 200 + data:null）。
     */
    @Transactional
    public ReconDiff markStatus(Long id, int status) {
        if (status != ReconDiff.HANDLED && status != ReconDiff.IGNORED) {
            throw new BizException(ResultCode.PARAM_ERROR, "只能标记为已处理或已忽略");
        }
        ReconDiff patch = new ReconDiff();
        patch.setStatus(status);
        int affected = diffMapper.update(patch, new LambdaUpdateWrapper<ReconDiff>()
                .eq(ReconDiff::getId, id)
                .eq(ReconDiff::getStatus, ReconDiff.WAIT));
        if (affected == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "差异不存在或已处理");
        }
        return diffMapper.selectById(id);
    }
}
