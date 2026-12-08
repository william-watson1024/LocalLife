package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.support.PageResults;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 平台侧的结算账单查询：全平台分页与导出（同步全量 / 异步 keyset 分页）。
 * <p>
 * 三条入口共用同一份过滤条件与排序（{@link #adminFilter}），保证列表与导出口径一致：
 * merchantId / status / periodDate 均可选，全部在分页前下推；商家名按当前页的 merchantId
 * 批量回填，不逐行回表。
 * <p>
 * 只读：账单生成在 {@link MerchantSettlementService}，打款状态记录在
 * {@link SettlementPayoutService}，商户侧查看在 {@link MerchantSettlementQueryService}。
 */
@Service
@RequiredArgsConstructor
public class AdminSettlementQueryService {

    /** 异步导出单页上限：配置写成很大的值也不会一次把内存打满。 */
    private static final int MAX_EXPORT_BATCH = 5000;
    /** 同步导出最多返回的账单行数；超过后提示改用异步导出。 */
    private static final int MAX_EXPORT_ROWS = 10000;

    private final MerchantSettlementMapper settlementMapper;
    private final MerchantNameLookup merchantNameLookup;

    /** 平台侧账单行：多出账单 id、商家标识与商家名（批量回填）。 */
    public record AdminSettlementRow(
            Long id,
            Long merchantId,
            String merchantName,
            LocalDate periodDate,
            Integer orderCount,
            BigDecimal grossAmount,
            BigDecimal commissionRate,
            BigDecimal commissionAmount,
            BigDecimal netAmount,
            Integer status,
            LocalDateTime paidAt,
            LocalDateTime createdAt) {}

    /**
     * 平台账单分页：merchantId / status / periodDate 均可选，过滤条件全部在分页前下推。
     * 商家名按当前页的 merchantId 批量回填，不逐行回表。
     */
    public PageResult<AdminSettlementRow> adminList(Long merchantId, Integer status,
                                                    LocalDate periodDate, PageQuery query) {
        requireStatus(status);
        IPage<MerchantSettlement> result = settlementMapper.selectPage(query.toPage(),
                adminFilter(merchantId, status, periodDate));

        Map<Long, String> merchantNames =
                merchantNameLookup.lookup(result.getRecords(), MerchantSettlement::getMerchantId);
        return PageResults.map(result,
                row -> toAdminRow(row, merchantName(merchantNames, row.getMerchantId())));
    }

    /**
     * 导出用的全量查询：过滤条件与排序和 {@link #adminList} 共用 {@link #adminFilter}，
     * 但不分页，返回全部匹配行。商家名同样批量回填，不逐行回表。
     * <p>
     * 同步导出接口用它；数据量大的导出应走 {@code settlement_export_task} 异步任务，
     * 那条路径用 {@link #adminExportBatch} 分页读，不会把全部行一次性加载进内存。
     */
    public List<AdminSettlementRow> adminExportRows(Long merchantId, Integer status,
                                                    LocalDate periodDate) {
        requireStatus(status);
        List<MerchantSettlement> rows = settlementMapper.selectList(
                adminFilter(merchantId, status, periodDate)
                        .last("LIMIT " + (MAX_EXPORT_ROWS + 1)));
        if (rows.size() > MAX_EXPORT_ROWS) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "导出数据超过 " + MAX_EXPORT_ROWS + " 条，请使用异步导出");
        }
        Map<Long, String> merchantNames =
                merchantNameLookup.lookup(rows, MerchantSettlement::getMerchantId);
        return rows.stream()
                .map(row -> toAdminRow(row, merchantName(merchantNames, row.getMerchantId())))
                .toList();
    }

    /**
     * 异步导出专用的单页查询：过滤条件与排序和 {@link #adminList} 共用 {@link #adminFilter}，
     * 按 {@code (period_date, id)} 的 keyset 从上一页最后一行继续往后取。
     * <p>
     * 为什么不用 {@code selectPage}：分页插件的 {@code maxLimit=100} 会把请求的 2000 悄悄压成 100，
     * 调用方按「返回行数小于每页大小」判断结束时会把导出截断；keyset 也不受 OFFSET 漂移影响
     * （导出期间新写入的账单只会排在游标之前，不会重复或跳行）。
     * <p>
     * 游标（上一页最后一行的 {@code period_date + id}）与每页行数由 {@link SettlementExportQuery}
     * 承载：首页游标为 null，limit 在方法内钳制到 1..5000。
     */
    public List<AdminSettlementRow> adminExportBatch(SettlementExportQuery query) {
        requireStatus(query.status());
        if ((query.beforePeriodDate() == null) != (query.beforeId() == null)) {
            throw new BizException(ResultCode.PARAM_ERROR, "导出游标必须同时包含日期和 id");
        }
        int size = Math.max(1, Math.min(query.limit(), MAX_EXPORT_BATCH));
        LambdaQueryWrapper<MerchantSettlement> wrapper =
                adminFilter(query.merchantId(), query.status(), query.periodDate());
        if (query.beforePeriodDate() != null && query.beforeId() != null) {
            wrapper.and(w -> w.lt(MerchantSettlement::getPeriodDate, query.beforePeriodDate())
                    .or(x -> x.eq(MerchantSettlement::getPeriodDate, query.beforePeriodDate())
                            .lt(MerchantSettlement::getId, query.beforeId())));
        }
        // 拼接进 SQL 的只有上面钳制过的 int，其余条件仍走预编译参数
        wrapper.last("LIMIT " + size);

        List<MerchantSettlement> rows = settlementMapper.selectList(wrapper);
        Map<Long, String> merchantNames =
                merchantNameLookup.lookup(rows, MerchantSettlement::getMerchantId);
        return rows.stream()
                .map(row -> toAdminRow(row, merchantName(merchantNames, row.getMerchantId())))
                .toList();
    }

    /** 平台账单的过滤条件与排序：列表和导出共用，保证两边口径与顺序一致。 */
    private LambdaQueryWrapper<MerchantSettlement> adminFilter(Long merchantId, Integer status,
                                                               LocalDate periodDate) {
        return new LambdaQueryWrapper<MerchantSettlement>()
                .eq(merchantId != null, MerchantSettlement::getMerchantId, merchantId)
                .eq(status != null, MerchantSettlement::getStatus, status)
                .eq(periodDate != null, MerchantSettlement::getPeriodDate, periodDate)
                .orderByDesc(MerchantSettlement::getPeriodDate)
                .orderByDesc(MerchantSettlement::getId);
    }

    /** 商家名缺失时用可读占位，避免管理端列表出现空白；null merchantId 保持 null。 */
    private static String merchantName(Map<Long, String> merchantNames, Long merchantId) {
        if (merchantId == null) {
            return null;
        }
        String name = merchantNames.get(merchantId);
        return name != null ? name : "商家 #" + merchantId;
    }

    private AdminSettlementRow toAdminRow(MerchantSettlement row, String merchantName) {
        return new AdminSettlementRow(
                row.getId(),
                row.getMerchantId(),
                merchantName,
                row.getPeriodDate(),
                row.getOrderCount(),
                row.getGrossAmount(),
                row.getCommissionRate(),
                row.getCommissionAmount(),
                row.getNetAmount(),
                row.getStatus(),
                row.getPaidAt(),
                row.getCreatedAt());
    }

    private static void requireStatus(Integer status) {
        if (status != null && status != MerchantSettlement.STATUS_UNPAID
                && status != MerchantSettlement.STATUS_PAID) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
    }
}
