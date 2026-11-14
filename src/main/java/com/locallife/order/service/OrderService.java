package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderMapper orderMapper;
    private final ProductMapper productMapper;
    private final UserCouponMapper userCouponMapper;

    public List<Order> myOrders(Long userId, Integer status) {
        return orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(status != null, Order::getStatus, status)
                .orderByDesc(Order::getCreatedAt));
    }

    public Order detail(Long userId, String orderNo) {
        Order o = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (o == null || !o.getUserId().equals(userId)) {
            throw new BizException(ResultCode.NOT_FOUND, "order not found");
        }
        return o;
    }

    /**
     * 下单：TODO(你来写)。
     *
     * 要定三件事：
     * 1. 先锁券还是先扣库存（顺序错了会死锁）
     * 2. 金额在服务端怎么算
     * 3. 事务边界画在哪
     */
    public Order create(Long userId, Long productId, Integer quantity, Long userCouponId) {
        throw new UnsupportedOperationException("TODO: order creation");
    }

    /** 取消：条件更新做守卫，影响行数为 0 就是状态不允许 */
    @Transactional
    public void cancel(Long userId, String orderNo) {
        Order o = detail(userId, orderNo);

        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getOrderNo, orderNo)
                .eq(Order::getStatus, Order.WAIT_PAY)
                .set(Order::getStatus, Order.CANCELLED)
                .set(Order::getClosedAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "order status does not allow cancel");
        }

        productMapper.update(null, new LambdaUpdateWrapper<Product>()
                .eq(Product::getId, o.getProductId())
                .setSql("stock = stock + 1, sold_count = sold_count - 1"));

        userCouponMapper.update(null, new LambdaUpdateWrapper<UserCoupon>()
                .eq(UserCoupon::getOrderNo, orderNo)
                .eq(UserCoupon::getStatus, 1)
                .set(UserCoupon::getStatus, 0)
                .set(UserCoupon::getOrderNo, null));
    }
}