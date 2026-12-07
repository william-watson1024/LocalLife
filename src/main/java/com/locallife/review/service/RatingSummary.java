package com.locallife.review.service;

import java.math.BigDecimal;

/** 商家评分汇总：average 保留 1 位小数，无可见评价为 0.0；count 为可见评价条数。 */
public record RatingSummary(BigDecimal average, long count) {
}
