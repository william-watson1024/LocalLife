package com.locallife.settlement.service;

import java.time.LocalDate;

/**
 * 平台账单导出的一页查询条件：筛选条件 + keyset 游标 + 每页行数。
 * <p>
 * {@code merchantId / status / periodDate} 与列表接口的过滤口径一致（都可为 null）；
 * 游标用上一页最后一行的 {@code (period_date, id)}，首页两个字段都为 null；
 * {@code limit} 由服务端钳制到 1..5000，调用方传多大都不会一次把内存打满。
 * <p>
 * 为什么用 keyset 而不是 offset：分页插件的 {@code maxLimit=100} 会把每页大小悄悄压小，
 * 调用方按「返回行数小于每页大小」判断结束会把导出截断；keyset 也不受导出期间新写入的影响。
 */
public record SettlementExportQuery(
        Long merchantId,
        Integer status,
        LocalDate periodDate,
        LocalDate beforePeriodDate,
        Long beforeId,
        int limit) {}
