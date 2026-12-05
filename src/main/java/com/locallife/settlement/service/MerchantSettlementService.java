package com.locallife.settlement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.readmodel.MerchantVerificationDaily;
import com.locallife.order.readmodel.MerchantVerificationMapper;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.entity.MerchantSettlementSummary;
import com.locallife.settlement.mapper.MerchantSettlementMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商家结算账单：按核销日归集、抽佣、记录打款状态。
 * <p>
 * 数据口径固定为**已核销**订单：只读 {@code merchant_verification}（按 merchant_id 组织的
 * 核销读模型），按 {@code verified_at} 的日期把当天各商家的 COUNT/SUM(pay_amount) 归集成一条账单：
 * <ul>
 *   <li>order_count = 当天核销笔数；gross_amount = 当天核销实付金额合计；</li>
 *   <li>commission_amount = gross_amount × commission_rate，HALF_UP 保留 2 位；</li>
 *   <li>net_amount = gross_amount − commission_amount，即平台应结给商家的金额。</li>
 * </ul>
 * 佣金率优先取单店 {@code merchant.commission_rate}（0-1，非空即覆盖），否则用全局配置
 * {@code settlement.commission-rate}（0-1）；生成时按 4 位小数落库，
 * 保证账单里展示的费率与计算时使用的费率一致。
 * <p>
 * 这里**只记账，不做真实分账/打款**：打款由平台线下完成，后台把状态从 0 改成 1 并记录 paid_at。
 * 同一 {@code (merchant_id, period_date)} 唯一，已存在（尤其是已打款）的账单不会被重跑覆盖；
 * 历史核销只能由管理员按日期手动补生成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MerchantSettlementService {

    private static final Set<Integer> STATUSES = Set.of(
            MerchantSettlement.STATUS_UNPAID, MerchantSettlement.STATUS_PAID);
    private static final int RATE_SCALE = 4;
    private static final int AMOUNT_SCALE = 2;
    /** 批量打款一次最多处理的账单数，避免一条 SQL 的 IN 列表过长。 */
    private static final int MAX_BATCH_PAY = 200;
    /** 异步导出单页上限：配置写成很大的值也不会一次把内存打满。 */
    private static final int MAX_EXPORT_BATCH = 5000;

    private final MerchantSettlementMapper settlementMapper;
    private final MerchantVerificationMapper verificationMapper;
    private final MerchantMapper merchantMapper;

    @Value("${settlement.commission-rate:0.10}")
    private BigDecimal commissionRate;

    /** 生成结果：本次新生成 / 因已存在而跳过的商家账单数。 */
    public record GenerateResult(LocalDate periodDate, int generated, int skipped) {}

    /** 批量打款结果：本次真正改成已打款的条数 / 已打款或不存在而跳过的条数。 */
    public record PayBatchResult(int paid, int skipped) {}

    /** 结算页顶部统计卡：待打款/已打款按应结金额汇总，另附本月已核销的量。 */
    public record Summary(
            BigDecimal pendingAmount,
            long pendingCount,
            BigDecimal paidAmount,
            long paidCount,
            long monthVerifiedCount,
            BigDecimal monthVerifiedAmount) {}

    /** 商户侧账单行：只暴露本店展示需要的字段。 */
    public record SettlementRow(
            LocalDate periodDate,
            Integer orderCount,
            BigDecimal grossAmount,
            BigDecimal commissionRate,
            BigDecimal commissionAmount,
            BigDecimal netAmount,
            Integer status,
            LocalDateTime paidAt) {}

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
     * 本店结算账单分页：status 为空表示全部，按结算日倒序、id 倒序兜住同一天。
     * merchantId 只由调用方从商户上下文取，不接受前端传参。
     */
    public PageResult<SettlementRow> merchantList(Long merchantId, Integer status, PageQuery query) {
        requireStatus(status);
        IPage<MerchantSettlement> result = settlementMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<MerchantSettlement>()
                        .eq(MerchantSettlement::getMerchantId, merchantId)
                        .eq(status != null, MerchantSettlement::getStatus, status)
                        .orderByDesc(MerchantSettlement::getPeriodDate)
                        .orderByDesc(MerchantSettlement::getId));

        Page<SettlementRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream().map(this::toRow).toList());
        return PageResult.of(out);
    }

    /**
     * 本店结算汇总。
     * <p>
     * 「待打款 / 已打款」是账单的应结金额（net_amount），不是核销流水金额；
     * 「本月核销」直接查核销读模型当月累计，和账单是否已经生成无关。
     */
    public Summary summary(Long merchantId) {
        MerchantSettlementSummary sum = settlementMapper.selectMerchantSummary(merchantId);
        LocalDateTime monthStart = LocalDate.now().withDayOfMonth(1).atStartOfDay();
        MerchantVerificationDaily month = verificationMapper.selectTotalsSince(merchantId, monthStart);

        return new Summary(
                nvl(sum == null ? null : sum.getPendingAmount()),
                nvl(sum == null ? null : sum.getPendingCount()),
                nvl(sum == null ? null : sum.getPaidAmount()),
                nvl(sum == null ? null : sum.getPaidCount()),
                month == null ? 0L : nvl(month.getOrderCount()),
                month == null ? BigDecimal.ZERO : nvl(month.getGrossAmount()));
    }

    /**
     * 平台账单分页：merchantId / status / periodDate 均可选，过滤条件全部在分页前下推。
     * 商家名按当前页的 merchantId 批量回填，不逐行回表。
     */
    public PageResult<AdminSettlementRow> adminList(Long merchantId, Integer status,
                                                    LocalDate periodDate, PageQuery query) {
        requireStatus(status);
        IPage<MerchantSettlement> result = settlementMapper.selectPage(query.toPage(),
                adminFilter(merchantId, status, periodDate));

        Map<Long, String> merchantNames = merchantNames(result.getRecords());
        Page<AdminSettlementRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream()
                .map(row -> toAdminRow(row, merchantNames.get(row.getMerchantId())))
                .toList());
        return PageResult.of(out);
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
                adminFilter(merchantId, status, periodDate));
        Map<Long, String> merchantNames = merchantNames(rows);
        return rows.stream()
                .map(row -> toAdminRow(row, merchantNames.get(row.getMerchantId())))
                .toList();
    }

    /**
     * 异步导出专用的单页查询：过滤条件与排序和 {@link #adminList} 共用 {@link #adminFilter}，
     * 按 {@code (period_date, id)} 的 keyset 从上一页最后一行继续往后取。
     * <p>
     * 为什么不用 {@code selectPage}：分页插件的 {@code maxLimit=100} 会把请求的 2000 悄悄压成 100，
     * 调用方按「返回行数小于每页大小」判断结束时会把导出截断；keyset 也不受 OFFSET 漂移影响
     * （导出期间新写入的账单只会排在游标之前，不会重复或跳行）。
     *
     * @param beforePeriodDate 上一页最后一行的 period_date；首页传 null
     * @param beforeId         上一页最后一行的 id；首页传 null
     * @param limit            每页行数，内部钳制到 1..5000
     */
    public List<AdminSettlementRow> adminExportBatch(Long merchantId, Integer status,
                                                     LocalDate periodDate,
                                                     LocalDate beforePeriodDate, Long beforeId,
                                                     int limit) {
        requireStatus(status);
        int size = Math.max(1, Math.min(limit, MAX_EXPORT_BATCH));
        LambdaQueryWrapper<MerchantSettlement> wrapper = adminFilter(merchantId, status, periodDate);
        if (beforePeriodDate != null && beforeId != null) {
            wrapper.and(w -> w.lt(MerchantSettlement::getPeriodDate, beforePeriodDate)
                    .or(x -> x.eq(MerchantSettlement::getPeriodDate, beforePeriodDate)
                            .lt(MerchantSettlement::getId, beforeId)));
        }
        // 拼接进 SQL 的只有上面钳制过的 int，其余条件仍走预编译参数
        wrapper.last("LIMIT " + size);

        List<MerchantSettlement> rows = settlementMapper.selectList(wrapper);
        Map<Long, String> merchantNames = merchantNames(rows);
        return rows.stream()
                .map(row -> toAdminRow(row, merchantNames.get(row.getMerchantId())))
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

    /**
     * 生成指定结算日的账单。
     * <p>
     * 只归集当天有核销记录的商家：{@code order_count = 0} 的商家不会出现在聚合结果里，
     * 自然跳过。已存在账单的商家一律跳过，不覆盖任何已有行（已打款的也不动）；
     * 并发下两个实例同时插入时靠唯一键兜底，后到的按 DuplicateKeyException 跳过。
     * <p>
     * 费率按商家决定：单店 {@code merchant.commission_rate} 非空时覆盖全局
     * {@code settlement.commission-rate}。本次会生成账单的商家一次批量取费率（一条 IN 查询），
     * 不逐店回表；账单落库的 {@code commission_rate} 就是该店这次实际使用的费率。
     */
    public GenerateResult generateFor(LocalDate periodDate) {
        if (periodDate == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择结算日期");
        }
        BigDecimal globalRate = normalizedRate();

        LocalDateTime from = periodDate.atStartOfDay();
        LocalDateTime to = periodDate.plusDays(1).atStartOfDay();
        List<MerchantVerificationDaily> aggregates = verificationMapper.selectDailyAggregate(from, to);
        if (aggregates.isEmpty()) {
            log.info("[结算] period={} 没有已核销订单，不生成账单", periodDate);
            return new GenerateResult(periodDate, 0, 0);
        }

        Set<Long> existing = new HashSet<>(settlementMapper.selectExistingMerchantIds(periodDate));

        // 只为「这次真会插入账单」的商家取费率：已存在账单、0 笔核销的店不需要查
        Set<Long> billableIds = aggregates.stream()
                .filter(aggregate -> nvl(aggregate.getOrderCount()) > 0)
                .map(MerchantVerificationDaily::getMerchantId)
                .filter(Objects::nonNull)
                .filter(merchantId -> !existing.contains(merchantId))
                .collect(Collectors.toSet());
        Map<Long, BigDecimal> overrides = commissionOverrides(billableIds);

        int generated = 0;
        int skipped = 0;
        for (MerchantVerificationDaily aggregate : aggregates) {
            long orderCount = nvl(aggregate.getOrderCount());
            if (orderCount <= 0) {
                // GROUP BY 不会产生 0 笔，防御性处理：没有核销的商家不生成空账单
                skipped++;
                continue;
            }
            if (existing.contains(aggregate.getMerchantId())) {
                skipped++;
                continue;
            }

            BigDecimal rate = effectiveRate(aggregate.getMerchantId(), globalRate, overrides);
            MerchantSettlement row = build(periodDate, aggregate, orderCount, rate);
            try {
                settlementMapper.insert(row);
                existing.add(aggregate.getMerchantId());
                generated++;
            } catch (DuplicateKeyException e) {
                // 另一个实例或手动补账刚好先生成了同一条：按跳过处理，不覆盖
                skipped++;
            }
        }

        log.info("[结算] period={} 商家={} 生成={} 跳过={} 全局费率={} 单店覆盖={}",
                periodDate, aggregates.size(), generated, skipped, globalRate, overrides.size());
        return new GenerateResult(periodDate, generated, skipped);
    }

    /**
     * 标记已打款：只做记录，不触发真实资金划转。
     * <p>
     * 条件更新 {@code id + status = 0}；重复点击、账单不存在或已打款时受影响行为 0，
     * 返回 BIZ_ERROR，而不是把已打款的 paid_at 覆盖掉。
     */
    public MerchantSettlement pay(Long id) {
        LocalDateTime now = LocalDateTime.now();
        int affected = settlementMapper.update(null, new LambdaUpdateWrapper<MerchantSettlement>()
                .eq(MerchantSettlement::getId, id)
                .eq(MerchantSettlement::getStatus, MerchantSettlement.STATUS_UNPAID)
                .set(MerchantSettlement::getStatus, MerchantSettlement.STATUS_PAID)
                .set(MerchantSettlement::getPaidAt, now)
                .set(MerchantSettlement::getUpdatedAt, now));
        if (affected == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "账单不存在或已打款");
        }
        return settlementMapper.selectById(id);
    }

    /**
     * 批量标记已打款：一条带 {@code status = 0} 条件的 UPDATE 完成，天然按行跳过
     * 已打款或不存在的账单，不会因为其中几条已打款而让整批失败。
     * <p>
     * ids 先做非空校验和去重；去重后 1–200 条。返回本次实际改成的条数和跳过条数，
     * 两者之和等于去重后的 id 数。不做真实资金划转，只记录状态与 paid_at。
     *
     * @throws BizException ids 为空、含 null 或去重后超过 200 条时，整批拒绝
     */
    @Transactional
    public PayBatchResult payBatch(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择要打款的账单");
        }
        if (ids.stream().anyMatch(Objects::isNull)) {
            throw new BizException(ResultCode.PARAM_ERROR, "账单 id 不能为空");
        }
        List<Long> distinct = ids.stream().distinct().toList();
        if (distinct.size() > MAX_BATCH_PAY) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "单次最多批量打款 " + MAX_BATCH_PAY + " 条账单");
        }

        LocalDateTime now = LocalDateTime.now();
        int paid = settlementMapper.update(null, new LambdaUpdateWrapper<MerchantSettlement>()
                .in(MerchantSettlement::getId, distinct)
                .eq(MerchantSettlement::getStatus, MerchantSettlement.STATUS_UNPAID)
                .set(MerchantSettlement::getStatus, MerchantSettlement.STATUS_PAID)
                .set(MerchantSettlement::getPaidAt, now)
                .set(MerchantSettlement::getUpdatedAt, now));
        int skipped = distinct.size() - paid;
        log.info("[结算] 批量打款 ids={} 去重后={} paid={} skipped={}",
                ids.size(), distinct.size(), paid, skipped);
        return new PayBatchResult(paid, skipped);
    }

    private MerchantSettlement build(LocalDate periodDate, MerchantVerificationDaily aggregate,
                                     long orderCount, BigDecimal rate) {
        BigDecimal gross = nvl(aggregate.getGrossAmount()).setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
        BigDecimal commission = gross.multiply(rate).setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
        MerchantSettlement row = new MerchantSettlement();
        row.setMerchantId(aggregate.getMerchantId());
        row.setPeriodDate(periodDate);
        row.setOrderCount((int) orderCount);
        row.setGrossAmount(gross);
        row.setCommissionRate(rate);
        row.setCommissionAmount(commission);
        row.setNetAmount(gross.subtract(commission));
        row.setStatus(MerchantSettlement.STATUS_UNPAID);
        return row;
    }

    /**
     * 单店佣金率覆盖值：只保留 {@code merchant.commission_rate} 非空的商家。
     * 一次 IN 批量查询，避免结算循环里逐店回表（N+1）。
     */
    private Map<Long, BigDecimal> commissionOverrides(Set<Long> merchantIds) {
        if (merchantIds.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectCommissionRates(merchantIds).stream()
                .filter(row -> row.getCommissionRate() != null)
                .collect(Collectors.toMap(Merchant::getId, Merchant::getCommissionRate, (a, b) -> a));
    }

    /**
     * 该商家本次实际使用的佣金率：单店覆盖优先，否则全局配置。
     * <p>
     * 覆盖值同样要求 0-1；越界说明数据绕过了接口校验（直接改库），这里直接报错，
     * 不静默回落到全局、也不截断，避免按错误费率结账。
     */
    private BigDecimal effectiveRate(Long merchantId, BigDecimal globalRate,
                                     Map<Long, BigDecimal> overrides) {
        BigDecimal override = merchantId == null ? null : overrides.get(merchantId);
        if (override == null) {
            return globalRate;
        }
        if (override.compareTo(BigDecimal.ZERO) < 0 || override.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "商家 #" + merchantId + " 的佣金率必须在 0 到 1 之间");
        }
        return override.setScale(RATE_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 全局佣金率必须是 0-1 的 BigDecimal，并按 4 位小数落库：
     * 计算佣金与账单展示使用同一精度，避免「显示 12.35% 实际按 12.3456% 算」。
     */
    private BigDecimal normalizedRate() {
        if (commissionRate == null
                || commissionRate.compareTo(BigDecimal.ZERO) < 0
                || commissionRate.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "佣金率配置 settlement.commission-rate 必须在 0 到 1 之间");
        }
        return commissionRate.setScale(RATE_SCALE, RoundingMode.HALF_UP);
    }

    private void requireStatus(Integer status) {
        if (status != null && !STATUSES.contains(status)) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
    }

    private SettlementRow toRow(MerchantSettlement row) {
        return new SettlementRow(
                row.getPeriodDate(),
                row.getOrderCount(),
                row.getGrossAmount(),
                row.getCommissionRate(),
                row.getCommissionAmount(),
                row.getNetAmount(),
                row.getStatus(),
                row.getPaidAt());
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

    /** 一次批量取商家名，避免每行回表；商家被删时名称为 null，前端回退成「商家 #id」。 */
    private Map<Long, String> merchantNames(List<MerchantSettlement> rows) {
        Set<Long> ids = rows.stream()
                .map(MerchantSettlement::getMerchantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName, (a, b) -> a));
    }

    private static long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal nvl(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
