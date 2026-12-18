package com.locallife.coupon.seckill;

import com.locallife.coupon.mapper.SeckillTransferMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class SeckillTransferLedger {
    private final SeckillTransferMapper mapper;

    /** 先记录意图再冻结。重复请求必须携带相同的调拨参数。 */
    @Transactional
    public void prepare(SeckillTransfer t) {
        validate(t, "PREPARED");
        if (mapper.insert(t, t.source(), "PREPARED") == 0) {
            verifyBinding(t, mapper.lock(t.transferId(), t.source()), false);
        }
    }

    /** 和撤销竞争同一来源行。只在扣减成功后把这条流水变成可投递消息。 */
    @Transactional
    public boolean debit(SeckillTransfer t) {
        SeckillTransfer current = mapper.lock(t.transferId(), t.source());
        verifyBinding(t, current, false);
        if (!"PREPARED".equals(current.status())) {
            return "DEBITED".equals(current.status());
        }
        if (mapper.debit(current) == 0) return false;
        if (mapper.advance(current, "PREPARED", "DEBITED") != 1) {
            throw new IllegalStateException("调拨转出状态更新失败");
        }
        return true;
    }

    @Transactional
    public boolean cancel(SeckillTransfer t) {
        if (mapper.advance(t, "PREPARED", "CANCELLED") == 1) return true;
        SeckillTransfer current = mapper.lock(t.transferId(), t.source());
        verifyBinding(t, current, false);
        return "CANCELLED".equals(current.status());
    }

    /** 只接受调用方从来源库重读的 DEBITED 流水，收据和配额加法同库提交。 */
    @Transactional
    public void credit(SeckillTransfer t) {
        validate(t, "DEBITED");
        if (mapper.insert(t, t.target(), "RECEIVED") == 0) {
            verifyBinding(t, mapper.lock(t.transferId(), t.target()), true);
            return;
        }
        if (mapper.credit(t, t.target()) != 1) {
            throw new IllegalStateException("调入桶不存在");
        }
    }

    public void credited(SeckillTransfer t) {
        mapper.advance(t, "DEBITED", "CREDITED");
    }

    public void finish(SeckillTransfer t) {
        if (mapper.advance(t, "CREDITED", "DONE") == 0) {
            mapper.advance(t, "CANCELLED", "DONE");
        }
    }

    public boolean active(long templateId) {
        return mapper.active(templateId, 0) > 0 || mapper.active(templateId, 1) > 0;
    }

    public SeckillTransfer find(String transferId, int source) {
        return mapper.find(transferId, source);
    }

    /** 把已选项排到队尾，失败记录不阻塞后面新到的调拨。 */
    @Transactional
    public List<SeckillTransfer> pending(int source, int limit) {
        var tasks = mapper.pending(source, limit);
        var time = java.time.LocalDateTime.now();
        for (var task : tasks) {
            mapper.rotate(task.transferId(), source, time);
        }
        return tasks;
    }

    private static void validate(SeckillTransfer t, String status) {
        if (t.transferId() == null || t.transferId().isBlank() || t.transferId().length() > 64
                || t.source() < 0 || t.source() > 1 || t.amount() <= 0 || !status.equals(t.status())) {
            throw new IllegalArgumentException("调拨参数无效");
        }
    }

    private static void verifyBinding(SeckillTransfer t, SeckillTransfer row, boolean receipt) {
        if (row == null || !row.transferId().equals(t.transferId()) || row.templateId() != t.templateId()
                || row.amount() != t.amount() || "RECEIVED".equals(row.status()) != receipt) {
            throw new IllegalStateException("调拨流水不存在或参数冲突");
        }
    }
}
