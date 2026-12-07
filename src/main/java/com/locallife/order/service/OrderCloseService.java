package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.event.AdminOrderEvent;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.order.support.OrderItemJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 关单：用户取消与超时关单共用同一条「改状态 + 释放券 + 回补库存」路径。
 * <p>
 * 前三件事写在订单分片库的同一个事务里；库存回补在默认库，只能等提交后再做
 * （{@link InventoryService#releaseAfterCommit}）。所以最坏情况是「单关了、库存晚几毫秒退回」，
 * 而不是「单没关、库存先退了」。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCloseService {

    private final OrderMapper orderMapper;
    private final UserCouponMapper userCouponMapper;
    private final InventoryService inventoryService;
    private final OrderItemJson orderItemJson;
    private final ApplicationEventPublisher events;
    private final OrderQueryService orderQueryService;
    private final OrderUserIndex orderUserIndex;

    /** 只有单号的入口（超时关单消息）：先经索引拿到 user_id，再按分片键路由。 */
    public Order findByOrderNo(String orderNo) {
        Long userId = orderUserIndex.userIdOf(orderNo);
        return userId == null ? null : orderMapper.selectByOrderNo(userId, orderNo);
    }

    /** 兜底扫描用：截止时间早于 before 的待支付订单。 */
    public List<Order> findExpiredBefore(LocalDateTime before, int limit) {
        return orderMapper.findExpired(before, limit);
    }

    /** 取消：条件更新做守卫，影响行数为 0 就是状态不允许 */
    @Transactional
    public void cancel(Long userId, String orderNo) {
        Order order = orderQueryService.detail(userId, orderNo);
        if (!close(order, Order.CANCELLED, false)) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单当前状态不允许取消");
        }
    }

    /**
     * 超时关单。返回 false 表示这条已经被别人处理了（用户取消、支付成功、或另一个消费者先到），
     * 调用方当成正常结果跳过即可，不要重试。
     */
    @Transactional
    public boolean closeExpired(Order order) {
        return close(order, Order.TIMEOUT_CLOSED, true);
    }

    /**
     * 关单的唯一入口：改状态、释放券、回补库存。
     * <p>
     * {@code requireDeadlinePassed} 是关单任务专用的保险：即使消息被提前投递
     * （时钟偏差、或者上游把 deadline 往后调了），也不会把还没到点的订单关掉。
     *
     * @return true 本次真正关掉了；false 说明状态已经不是待支付，什么都没改
     */
    private boolean close(Order o, int targetStatus, boolean requireDeadlinePassed) {
        LocalDateTime closedAt = LocalDateTime.now();
        LambdaUpdateWrapper<Order> guard = new LambdaUpdateWrapper<Order>()
                .eq(Order::getUserId, o.getUserId())
                .eq(Order::getOrderNo, o.getOrderNo())
                .eq(Order::getStatus, Order.WAIT_PAY)
                .set(Order::getStatus, targetStatus)
                .set(Order::getClosedAt, closedAt);
        if (requireDeadlinePassed) {
            guard.lt(Order::getPayDeadline, LocalDateTime.now());
        }
        if (orderMapper.update(null, guard) == 0) {
            return false;
        }

        // 条件更新不回填实体，给管理端索引事件补上关单后的状态与时间；
        // AFTER_COMMIT 监听器按 order_no upsert，写失败只记日志，不影响关单。
        o.setStatus(targetStatus);
        o.setClosedAt(closedAt);
        events.publishEvent(AdminOrderEvent.closed(o));

        releaseCoupon(o.getOrderNo(), o.getUserId());
        // 多菜品：按明细逐件回补；旧单 items_json 为空时 resolve 会回退到 product_id/quantity
        List<OrderItem> items = orderItemJson.resolve(o);
        if (items.isEmpty()) {
            log.warn("[关单] 订单没有可回补的明细 orderNo={}", o.getOrderNo());
            return true;
        }
        inventoryService.releaseAfterCommit(o.getOrderNo(), items,
                targetStatus == Order.CANCELLED ? "USER_CANCEL" : "TIMEOUT_CLOSE");
        return true;
    }

    /**
     * 释放券，顺手判过期。
     * <p>
     * 券在下单时是「没过期」才锁得上的，但订单可能挂着好几分钟，这期间它可能到期。
     * 直接置回 0 会让「我的券」里出现一张「未使用但已过期」的券，要等过期任务下一轮才修；
     * 放进同一条 UPDATE 里用 CASE 分流，关单这一刻状态就是对的。
     */
    private void releaseCoupon(String orderNo, Long userId) {
        userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId)
                .eq(UserCoupon::getOrderNo, orderNo)
                .eq(UserCoupon::getStatus, UserCoupon.LOCKED)
                .set(UserCoupon::getOrderNo, null)
                .setSql("status = CASE WHEN expire_at <= NOW() THEN 3 ELSE 0 END"));
    }
}
