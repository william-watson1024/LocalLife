package com.locallife.coupon.seckill;

/** 来源桶、本次调拨量一经落库不可更改。 */
public record SeckillTransfer(String transferId, long templateId, int source, int amount, String status) {
    public int target() {
        return 1 - source;
    }
}
