package com.locallife.coupon.task;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 失败明细的游标：编码上一页最后一行的 {@code (rowNo, id)}。
 * <p>
 * 只对当前任务和当前筛选有效；切换任务或「待处理/已解决/全部」时必须重置游标。
 * 用 Base64URL 不带 padding，避免 URL 转义问题。
 */
record CouponTaskFailCursor(int rowNo, long id) {

    String encode() {
        String raw = rowNo + ":" + id;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static CouponTaskFailCursor decode(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            String text = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8);
            int sep = text.indexOf(':');
            if (sep <= 0 || sep == text.length() - 1) {
                throw new IllegalArgumentException("bad cursor");
            }
            int rowNo = Integer.parseInt(text.substring(0, sep));
            long id = Long.parseLong(text.substring(sep + 1));
            if (rowNo < 1 || id <= 0) {
                throw new IllegalArgumentException("bad cursor range");
            }
            return new CouponTaskFailCursor(rowNo, id);
        } catch (IllegalArgumentException e) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页游标无效");
        }
    }
}
