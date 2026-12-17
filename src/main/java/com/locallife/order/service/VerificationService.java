package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderVerification;
import com.locallife.order.event.MerchantOrderEvent;
import com.locallife.order.event.VerificationCompletedEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.mapper.OrderVerificationMapper;
import com.locallife.order.mapper.OrderVoucherRouteMapper;
import com.locallife.order.readmodel.MerchantVerification;
import com.locallife.order.readmodel.MerchantVerificationMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 商户核销。
 * <p>
 * 只认「已支付」的订单，核销后状态落到 60。三个入口共用同一套校验：
 * 预览（只读）、执行（锁行 + 事务）、今日记录。
 * <p>
 * 幂等的实现分两层：先锁订单行，后到的请求读到 60 直接返回；
 * {@code order_verification.uk_order} 是兜底，撞上了说明数据不一致，回滚而不是吞掉。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VerificationService {

    private static final Pattern VOUCHER_CODE = Pattern.compile("\\d{8}");

    /** 不满足核销前提的状态及其可读原因；PAID 不在表里，由 requireVerifiableStatus 放行。 */
    private static final Map<Integer, String> VERIFY_STATUS_ERRORS = Map.of(
            Order.WAIT_PAY, "订单未支付，无法核销",
            Order.CANCELLED, "订单已取消",
            Order.TIMEOUT_CLOSED, "订单已超时关闭",
            Order.ABNORMAL, "订单状态异常，请联系客服",
            Order.REFUNDING, "订单退款中，不能核销",
            Order.REFUNDED, "订单已退款，不能核销");

    private final OrderMapper orderMapper;
    private final OrderVerificationMapper verificationMapper;
    private final OrderVoucherRouteMapper voucherRouteMapper;
    private final MerchantVerificationMapper merchantVerificationMapper;
    private final MerchantNotificationPort merchantNotifications;
    private final ApplicationEventPublisher events;

    /**
     * 读模型开关：false 时"今日核销"回落到账本查询（D 的单表广播），
     * 用于读模型出问题时不改代码就能切换。写路径仍然维护读模型，切回来是热的。
     */
    @Value("${merchant.verify.read-model.enabled:true}")
    private boolean readModelEnabled;

    public record Result(
            String orderNo,
            String voucherCode,
            Integer status,
            String productTitle,
            Integer quantity,
            BigDecimal payAmount,
            LocalDateTime paidAt,
            LocalDateTime verifiedAt,
            boolean alreadyVerified) {}

    /**
     * 核销预览：只查不改。
     * <p>
     * 不加锁，也不开事务——预览天然可能过期，真正的判断在执行时再做一次。
     */
    public Result preview(Long merchantId, String rawCode) {
        String code = normalizeCode(rawCode);
        Order order = findByVoucherCode(code);
        // 先判归属：不是本店的券不能借预览接口探订单状态
        requireOwnership(order, merchantId);

        if (order.getStatus() != null && order.getStatus() == Order.VERIFIED) {
            return toResult(order, true);
        }
        requireVerifiableStatus(order.getStatus());
        return toResult(order, false);
    }

    /**
     * 执行核销。
     * <p>
     * 锁订单行、改状态、插核销记录三件事在同一个事务里：更新没命中或记录插不进去，
     * 整个事务回滚，不会留下「订单 60 但没有核销记录」或反过来的半截状态。
     */
    @Transactional
    public Result verify(Long merchantId, Long staffId, String rawCode) {
        if (staffId == null) {
            // 核销记录 staff_id 是 NOT NULL；先给可读错误，不把数据库约束异常抛给前端
            throw new BizException(ResultCode.PARAM_ERROR, "核销员工不能为空");
        }
        String code = normalizeCode(rawCode);

        Order probe = findByVoucherCode(code);
        requireOwnership(probe, merchantId);
        Order order = lockVerifiableOrder(probe, code, merchantId);

        if (order.getStatus() != null && order.getStatus() == Order.VERIFIED) {
            return repeatVerification(order, merchantId, staffId);
        }
        requireVerifiableStatus(order.getStatus());

        // 截到秒：orders.verified_at 是 DATETIME(0)，带纳秒的 now 写库会被四舍五入，
        // 本次响应和之后查到的核销时间就会差 1 秒
        LocalDateTime now = LocalDateTime.now().withNano(0);
        markVerified(order, now);

        OrderVerification record = insertVerificationRecord(order, merchantId, staffId, now);
        if (verificationMapper.enqueue(record.getOrderNo()) != 1) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "核销同步任务写入失败");
        }
        order.setStatus(Order.VERIFIED);
        order.setVerifiedAt(now);
        // 提交之后（AFTER_COMMIT）写商家读模型；写失败保留待办，不影响本次核销结果。
        // 订单读模型和核销读模型用同一个快照，两个监听器互不依赖。
        publishVerified(order, record);
        log.info("[核销] 成功 orderNo={} merchantId={} staffId={}", order.getOrderNo(), merchantId, staffId);
        return toResult(order, false);
    }

    /** 锁订单行后再校验一次券码与归属：并发核销必须排队到前一个事务提交之后。 */
    private Order lockVerifiableOrder(Order probe, String code, Long merchantId) {
        // 必须先锁行：后到的请求要排队，等前一个提交后读到 60 再走幂等分支
        Order order = orderMapper.selectByOrderNoForUpdate(probe.getUserId(), probe.getOrderNo());
        if (order == null || !code.equals(order.getVoucherCode())) {
            throw new BizException(ResultCode.NOT_FOUND, "券码不存在");
        }
        requireOwnership(order, merchantId);
        return order;
    }

    /** 已核销的重复请求：补一次读模型后按幂等结果返回，不再改任何状态。 */
    private Result repeatVerification(Order order, Long merchantId, Long staffId) {
        log.info("[核销] 重复核销，幂等返回 orderNo={} merchantId={} staffId={}",
                order.getOrderNo(), merchantId, staffId);
        publishCompleted(order);
        return toResult(order, true);
    }

    /** 条件更新订单状态；持有行锁还更新不到 1 行，说明状态在这一刻被动过，交给上层回滚重试。 */
    private void markVerified(Order order, LocalDateTime now) {
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, order.getUserId())
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, Order.PAID)
                .set(Order::getStatus, Order.VERIFIED)
                .set(Order::getVerifiedAt, now));
        if (rows != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单状态已变更，请重新查询后再核销");
        }
    }

    /** 写核销记录；uk_order 冲突说明数据不一致，必须让事务回滚而不是吞掉。 */
    private OrderVerification insertVerificationRecord(Order order, Long merchantId, Long staffId,
                                                       LocalDateTime now) {
        OrderVerification record = new OrderVerification();
        record.setOrderNo(order.getOrderNo());
        record.setMerchantId(merchantId);
        record.setStaffId(staffId);
        record.setVerifiedAt(now);
        // 核销时把展示字段写成快照：今日核销只读本表，不再回表 join 订单
        record.setVoucherCode(order.getVoucherCode());
        record.setProductTitle(order.getProductTitle());
        record.setQuantity(order.getQuantity());
        record.setPayAmount(order.getPayAmount());
        record.setPaidAt(order.getPaidAt());
        try {
            if (verificationMapper.insert(record) != 1) {
                // 0 行说明记录没写成：订单不能留在 60，交给事务回滚
                throw new BizException(ResultCode.SYSTEM_ERROR, "核销记录写入失败");
            }
        } catch (DuplicateKeyException e) {
            // 正常重复请求在锁后读到 60 时就已经返回了，走不到这里。
            // 能撞 uk_order 说明订单是 20 但核销记录已存在——数据不一致，
            // 必须让事务回滚，不能记一条日志就当核销成功。
            handleDuplicateKey(order, merchantId, staffId);
        }
        return record;
    }

    private void handleDuplicateKey(Order order, Long merchantId, Long staffId) {
        log.error("[核销] 核销记录唯一键冲突，回滚本次核销 orderNo={} merchantId={} staffId={}",
                order.getOrderNo(), merchantId, staffId);
        // 通知用独立事务提交（REQUIRES_NEW）：本次核销回滚后，告警仍要留给商户。
        // 通知失败不影响下面原本要抛的业务异常。
        try {
            merchantNotifications.notifyVerifyConflict(merchantId, order.getOrderNo());
        } catch (Exception notifyError) {
            log.error("[核销] 写商家通知失败 orderNo={}", order.getOrderNo(), notifyError);
        }
        throw new BizException(ResultCode.BIZ_ERROR, "核销记录冲突，本次核销未生效，请重试");
    }

    private void publishVerified(Order order, OrderVerification record) {
        events.publishEvent(new VerificationCompletedEvent(record));
        events.publishEvent(MerchantOrderEvent.verified(order));
    }

    /** 今日核销记录，最多 100 条。默认读商家读模型；开关关掉时回落到账本。 */
    public List<Result> today(Long merchantId) {
        LocalDateTime since = LocalDate.now().atStartOfDay();
        if (readModelEnabled) {
            return merchantVerificationMapper.selectToday(merchantId, since).stream()
                    .map(this::toResult)
                    .toList();
        }
        return verificationMapper.selectToday(merchantId, since).stream()
                .map(this::toResult)
                .toList();
    }

    private Order findByVoucherCode(String code) {
        OrderVoucherRouteMapper.Route route = voucherRouteMapper.find(code);
        Order order = route == null ? null : orderMapper.selectByOrderNo(route.userId(), route.orderNo());
        if (order == null || !code.equals(order.getVoucherCode())) {
            throw new BizException(ResultCode.NOT_FOUND, "券码不存在");
        }
        return order;
    }

    private String normalizeCode(String rawCode) {
        // 前端券卡把 8 位码分两段展示，复制粘贴可能带空格，这里统一去掉
        String code = rawCode == null ? "" : rawCode.replaceAll("\\s+", "");
        if (!VOUCHER_CODE.matcher(code).matches()) {
            throw new BizException(ResultCode.PARAM_ERROR, "券码为 8 位数字");
        }
        return code;
    }

    private void requireOwnership(Order order, Long merchantId) {
        if (merchantId == null || !merchantId.equals(order.getMerchantId())) {
            // 不区分「券不存在」和「不是本店的券」：状态信息更不能带出去
            throw new BizException(ResultCode.FORBIDDEN, "该券不属于本店");
        }
    }

    private void requireVerifiableStatus(Integer status) {
        int value = status == null ? 0 : status;
        String message = VERIFY_STATUS_ERRORS.get(value);
        if (message != null) {
            throw new BizException(ResultCode.BIZ_ERROR, message);
        }
        if (value != Order.PAID) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单状态不支持核销");
        }
    }

    private Result toResult(Order order, boolean alreadyVerified) {
        return new Result(
                order.getOrderNo(),
                order.getVoucherCode(),
                order.getStatus(),
                order.getProductTitle(),
                order.getQuantity(),
                order.getPayAmount(),
                order.getPaidAt(),
                order.getVerifiedAt(),
                alreadyVerified);
    }

    /**
     * 今日核销的一行：数据全部来自核销记录的快照。
     * 状态固定 60——能出现在这张表里就说明核销已经发生。
     */
    private Result toResult(OrderVerification record) {
        return new Result(
                record.getOrderNo(),
                record.getVoucherCode(),
                Order.VERIFIED,
                record.getProductTitle(),
                record.getQuantity(),
                record.getPayAmount(),
                record.getPaidAt(),
                record.getVerifiedAt(),
                true);
    }

    /** 读模型的一行：字段和账本快照一一对应，状态同样是固定的 60。 */
    private Result toResult(MerchantVerification row) {
        return new Result(
                row.getOrderNo(),
                row.getVoucherCode(),
                Order.VERIFIED,
                row.getProductTitle(),
                row.getQuantity(),
                row.getPayAmount(),
                row.getPaidAt(),
                row.getVerifiedAt(),
                true);
    }

    /**
     * 幂等分支顺手补一次读模型：如果上一次提交后进程死在了"写读模型"之前，
     * 店员重复扫一次就能自愈，不必等对账。读不到记录说明数据不一致，交给对账日志。
     */
    private void publishCompleted(Order order) {
        OrderVerification existing = verificationMapper.selectOne(
                new LambdaQueryWrapper<OrderVerification>().eq(OrderVerification::getOrderNo, order.getOrderNo()));
        if (existing != null) {
            events.publishEvent(new VerificationCompletedEvent(existing));
            // 订单行可能也漏了；order 仍是核销后的快照（status=60、verifiedAt 已有）
            events.publishEvent(MerchantOrderEvent.verified(order));
        }
    }
}
