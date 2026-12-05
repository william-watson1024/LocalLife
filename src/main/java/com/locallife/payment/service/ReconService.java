package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.ReconDiff;
import com.locallife.payment.gateway.BillRow;
import com.locallife.payment.mapper.PaymentRecordMapper;
import com.locallife.payment.mapper.ReconDiffMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 对账比对：拿渠道账单和本地流水逐笔对。
 * <p>
 * 时间窗口是**非对称**的，这是最容易写错的地方：
 * 渠道账单按「交易时间」归类，本地 {@code payment_record.created_at} 是「回调入账时间」，
 * 一笔 23:59:50 的支付可能 00:00:05 才入账。所以本地要取账单日前后各一天，
 * 否则跨天的那笔会同时被报成「渠道有本地无」和「本地有渠道无」。
 * <p>
 * 判「本地有渠道无」时只用账单日当天的本地流水，避免把前后一天的正常单误报进来。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReconService {

    private final PaymentRecordMapper recordMapper;
    private final ReconDiffMapper diffMapper;

    public record Summary(int channelCount, int localCount, int diffCount) {
    }

    public Summary compare(String channel, LocalDate billDate, List<BillRow> channelRows) {
        LocalDateTime from = billDate.minusDays(1).atStartOfDay();
        LocalDateTime to = billDate.plusDays(1).atTime(LocalTime.MAX);

        List<PaymentRecord> local = recordMapper.selectList(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getChannel, channel)
                .ge(PaymentRecord::getCreatedAt, from)
                .le(PaymentRecord::getCreatedAt, to));

        Map<String, PaymentRecord> localByOrderNo = new HashMap<>();
        for (PaymentRecord record : local) {
            localByOrderNo.putIfAbsent(record.getOrderNo(), record);
        }

        Set<String> channelOrderNos = new HashSet<>();
        List<ReconDiff> diffs = new ArrayList<>();

        // 渠道视角：账单里有、本地有没有？金额对不对？状态对不对？
        for (BillRow row : channelRows) {
            if (row.orderNo() == null || row.orderNo().isBlank()) {
                continue;
            }
            channelOrderNos.add(row.orderNo());
            PaymentRecord localRecord = localByOrderNo.get(row.orderNo());

            if (localRecord == null) {
                diffs.add(build(billDate, channel, row.orderNo(), row.channelTradeNo(),
                        ReconDiff.CHANNEL_ONLY, null, row.amount(),
                        "渠道有这笔，本地前后一天都找不到"));
                continue;
            }

            if (!sameAmount(localRecord.getAmount(), row.amount())) {
                diffs.add(build(billDate, channel, row.orderNo(), row.channelTradeNo(),
                        ReconDiff.AMOUNT_MISMATCH, localRecord.getAmount(), row.amount(),
                        "金额不一致"));
                continue;
            }

            String status = row.status() == null ? "" : row.status().toUpperCase();
            if ("CLOSED".equals(status) || "REVOKED".equals(status)) {
                diffs.add(build(billDate, channel, row.orderNo(), row.channelTradeNo(),
                        ReconDiff.STATUS_MISMATCH, localRecord.getAmount(), row.amount(),
                        "渠道状态 " + status + "，本地记为成功"));
            }
        }

        // 本地视角：账单日当天入账的，渠道账单里有没有？
        for (PaymentRecord record : local) {
            if (record.getCreatedAt() == null
                    || !record.getCreatedAt().toLocalDate().equals(billDate)) {
                continue;
            }
            if (channelOrderNos.contains(record.getOrderNo())) {
                continue;
            }
            diffs.add(build(billDate, channel, record.getOrderNo(), record.getChannelTradeNo(),
                    ReconDiff.LOCAL_ONLY, record.getAmount(), null, "本地有这笔，渠道账单里没有"));
        }

        int saved = 0;
        for (ReconDiff diff : diffs) {
            try {
                diffMapper.insert(diff);
                saved++;
            } catch (DuplicateKeyException e) {
                // 同一天重跑：这条差异已经记过了
            }
        }

        log.info("[对账] date={} channel={} 渠道={} 本地={} 差异={} 新入库={}",
                billDate, channel, channelRows.size(), local.size(), diffs.size(), saved);
        return new Summary(channelRows.size(), local.size(), diffs.size());
    }

    private boolean sameAmount(BigDecimal local, BigDecimal channel) {
        return local != null && channel != null && local.compareTo(channel) == 0;
    }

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
     */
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

    private ReconDiff build(LocalDate billDate, String channel, String orderNo, String channelTradeNo,
                            String type, BigDecimal localAmount, BigDecimal channelAmount, String detail) {
        ReconDiff diff = new ReconDiff();
        diff.setBillDate(billDate);
        diff.setChannel(channel);
        diff.setOrderNo(orderNo);
        diff.setChannelTradeNo(channelTradeNo);
        diff.setType(type);
        diff.setLocalAmount(localAmount);
        diff.setChannelAmount(channelAmount);
        diff.setDetail(detail);
        diff.setStatus(ReconDiff.WAIT);
        return diff;
    }
}
