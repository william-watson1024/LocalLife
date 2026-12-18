package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;

/**
 * 一次 Lua 预扣的结果快照：返回码/剩余库存/已领数、活动快照、预扣时刻与待投递消息。
 * <p>
 * 把“结果码 → 业务含义”的映射放在值对象里，调用方只读语义方法（是否预扣成功、
 * 是否已在队列中、拒绝原因），不用在编排代码里对魔法数字 switch。
 */
record SeckillPreDeductResult(long[] values, SeckillMeta meta, long now,
                              SeckillClaimMessage message) {

    boolean preDeducted() {
        return values[0] == 1;
    }

    boolean alreadyQueued() {
        return values[0] == 5;
    }

    boolean needsTransfer() {
        return values[0] == 6;
    }

    long bucketRemaining() {
        return preDeducted() && values.length > 3 ? values[3] : -1;
    }

    long remaining() {
        return values[1];
    }

    /** 只对“未预扣成功”的结果调用：把 Lua 返回码翻译成对外业务异常。 */
    BizException rejection() {
        int code = (int) values[0];
        return switch (code) {
            case 3 -> new BizException(ResultCode.BIZ_ERROR, "活动未开始");
            case 4 -> new BizException(ResultCode.BIZ_ERROR, "活动已结束");
            case 6 -> new BizException(ResultCode.BIZ_ERROR, "库存调拨中，请稍后重试");
            case 0 -> new BizException(ResultCode.BIZ_ERROR, "该券已抢完");
            case 2 -> new BizException(ResultCode.BIZ_ERROR,
                    "最多领取 " + meta.perUserLimit() + " 张");
            default -> new BizException(ResultCode.SYSTEM_ERROR, SeckillClaimErrors.UNAVAILABLE);
        };
    }
}
