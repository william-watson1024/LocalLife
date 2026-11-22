package com.locallife.common.id;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;

/**
 * 外部输入的 canonical ID 边界校验。
 * <p>
 * 所有 controller / service 入口在拿 requestId、claimId 拼 Redis key 或写 MySQL 之前
 * 必须先经过这里；不要把请求体里的原始字符串直接拼进 key。
 */
public final class CanonicalIds {

    private CanonicalIds() {}

    public static CanonicalId required(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, field + " 不能为空");
        }
        try {
            return CanonicalId.of(raw);
        } catch (IllegalArgumentException e) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    field + " 不合法：只能包含字母、数字、-、_，长度 8-64");
        }
    }

    /** 空值返回 null；用于可选 requestId。 */
    public static CanonicalId optional(String raw, String field) {
        if (raw == null || raw.isBlank()) return null;
        return required(raw, field);
    }
}
