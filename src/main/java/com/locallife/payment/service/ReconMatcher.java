package com.locallife.payment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.ReconDiff;
import com.locallife.payment.gateway.BillRow;
import com.locallife.payment.mapper.PaymentRecordMapper;
import lombok.RequiredArgsConstructor;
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
 * 对账比对：拿渠道账单和本地流水逐笔对，产出一批待落库的差异。
 * <p>
 * 只负责「比」，不负责落库与日志，也不提供后台查询：写口给 {@link ReconService}，
 * 后台只读/标记走 {@link ReconQueryService}。
 * <p>
 * 时间窗口是**非对称**的，这是最容易写错的地方：
 * 渠道账单按「交易时间」归类，本地 {@code payment_record.created_at} 是「回调入账时间」，
 * 一笔 23:59:50 的支付可能 00:00:05 才入账。所以本地要取账单日前后各一天，
 * 否则跨天的那笔会同时被报成「渠道有本地无」和「本地有渠道无」。
 * <p>
 * 判「本地有渠道无」时只用账单日当天的本地流水，避免把前后一天的正常单误报进来。
 */
@Service
@RequiredArgsConstructor
public class ReconMatcher {

    private final PaymentRecordMapper recordMapper;

    /** 比对结果：待落库的差异，以及本地前后一天窗口内的流水数。 */
    public record Matched(List<ReconDiff> diffs, int localCount) {
    }

    /** 一次比对共享的上下文：账单日、渠道，以及按单号索引的本地流水和累积的差异。 */
    private record ReconView(
            String channel,
            LocalDate billDate,
            Map<String, PaymentRecord> localByOrderNo,
            Set<String> channelOrderNos,
            List<ReconDiff> diffs) {
    }

    /** 一条待落库的差异；账单日与渠道统一由 {@link ReconView} 带上。 */
    private record DiffDraft(
            String orderNo,
            String channelTradeNo,
            String type,
            BigDecimal localAmount,
            BigDecimal channelAmount,
            String detail) {
    }

    public Matched match(String channel, LocalDate billDate, List<BillRow> channelRows) {
        LocalDateTime from = billDate.minusDays(1).atStartOfDay();
        LocalDateTime to = billDate.plusDays(1).atTime(LocalTime.MAX);

        List<PaymentRecord> local = recordMapper.selectList(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getChannel, channel)
                .ge(PaymentRecord::getCreatedAt, from)
                .le(PaymentRecord::getCreatedAt, to));

        ReconView view = new ReconView(channel, billDate, indexByOrderNo(local),
                new HashSet<>(), new ArrayList<>());
        for (BillRow row : channelRows) {
            compareChannelRow(row, view);
        }
        for (PaymentRecord record : local) {
            compareLocalRecord(record, view);
        }
        return new Matched(view.diffs(), local.size());
    }

    private Map<String, PaymentRecord> indexByOrderNo(List<PaymentRecord> local) {
        Map<String, PaymentRecord> localByOrderNo = new HashMap<>();
        for (PaymentRecord record : local) {
            localByOrderNo.putIfAbsent(record.getOrderNo(), record);
        }
        return localByOrderNo;
    }

    /** 渠道视角：账单里有、本地有没有？金额对不对？状态对不对？ */
    private void compareChannelRow(BillRow row, ReconView view) {
        if (row.orderNo() == null || row.orderNo().isBlank()) {
            return;
        }
        view.channelOrderNos().add(row.orderNo());
        PaymentRecord localRecord = view.localByOrderNo().get(row.orderNo());

        if (localRecord == null) {
            addDiff(view, new DiffDraft(row.orderNo(), row.channelTradeNo(), ReconDiff.CHANNEL_ONLY,
                    null, row.amount(), "渠道有这笔，本地前后一天都找不到"));
            return;
        }
        if (!sameAmount(localRecord.getAmount(), row.amount())) {
            addDiff(view, new DiffDraft(row.orderNo(), row.channelTradeNo(), ReconDiff.AMOUNT_MISMATCH,
                    localRecord.getAmount(), row.amount(), "金额不一致"));
            return;
        }
        checkChannelStatus(view, row, localRecord);
    }

    /** 金额对得上时再看渠道状态：CLOSED / REVOKED 说明这笔在渠道侧并不算成功。 */
    private void checkChannelStatus(ReconView view, BillRow row, PaymentRecord localRecord) {
        String status = row.status() == null ? "" : row.status().toUpperCase();
        if ("CLOSED".equals(status) || "REVOKED".equals(status)) {
            addDiff(view, new DiffDraft(row.orderNo(), row.channelTradeNo(), ReconDiff.STATUS_MISMATCH,
                    localRecord.getAmount(), row.amount(), "渠道状态 " + status + "，本地记为成功"));
        }
    }

    /** 本地视角：账单日当天入账的，渠道账单里有没有？ */
    private void compareLocalRecord(PaymentRecord record, ReconView view) {
        if (record.getCreatedAt() == null
                || !record.getCreatedAt().toLocalDate().equals(view.billDate())) {
            return;
        }
        if (view.channelOrderNos().contains(record.getOrderNo())) {
            return;
        }
        addDiff(view, new DiffDraft(record.getOrderNo(), record.getChannelTradeNo(), ReconDiff.LOCAL_ONLY,
                record.getAmount(), null, "本地有这笔，渠道账单里没有"));
    }

    private void addDiff(ReconView view, DiffDraft draft) {
        view.diffs().add(toDiff(view, draft));
    }

    private ReconDiff toDiff(ReconView view, DiffDraft draft) {
        ReconDiff diff = new ReconDiff();
        diff.setBillDate(view.billDate());
        diff.setChannel(view.channel());
        diff.setOrderNo(draft.orderNo());
        diff.setChannelTradeNo(draft.channelTradeNo());
        diff.setType(draft.type());
        diff.setLocalAmount(draft.localAmount());
        diff.setChannelAmount(draft.channelAmount());
        diff.setDetail(draft.detail());
        diff.setStatus(ReconDiff.WAIT);
        return diff;
    }

    private boolean sameAmount(BigDecimal local, BigDecimal channel) {
        return local != null && channel != null && local.compareTo(channel) == 0;
    }
}
