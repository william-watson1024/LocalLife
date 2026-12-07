package com.locallife.coupon.task;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 运营后台发券失败查询的公共口径：失败任务状态集合、关键词/时间范围/状态校验、导出上限。
 * <p>
 * 任务列表、统计和失败明细导出共用同一组校验，避免同一份参数在三个入口各校验一遍后口径分叉。
 */
final class CouponTaskAdminFilters {

    /** 失败任务的 status 口径：已中断、部分成功、失败。 */
    static final List<Integer> FAILED_STATUSES = List.of(
            CouponTask.INTERRUPTED, CouponTask.PARTIAL_SUCCESS, CouponTask.FAILED);

    /** 单任务导出上限；先校验再写响应，避免响应提交后才发现超限。 */
    static final int MAX_EXPORT = 50_000;

    private static final int MAX_KEYWORD_LENGTH = 64;

    private CouponTaskAdminFilters() {}

    static String normalizeKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) return null;
        String value = keyword.trim();
        if (value.length() > MAX_KEYWORD_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "关键词过长");
        }
        return value;
    }

    static void validateRange(LocalDateTime from, LocalDateTime to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new BizException(ResultCode.PARAM_ERROR, "时间范围不正确");
        }
    }

    static void validateTaskStatus(Integer status) {
        if (status != null && !FAILED_STATUSES.contains(status)) {
            throw new BizException(ResultCode.PARAM_ERROR, "任务状态不正确");
        }
    }
}
