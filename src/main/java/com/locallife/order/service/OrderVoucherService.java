package com.locallife.order.service;

import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderVoucherRouteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;

@Service
@RequiredArgsConstructor
public class OrderVoucherService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private final OrderVoucherRouteMapper routeMapper;

    /**
     * 先提交默认库的全局占位，再让支付事务更新订单。
     * 支付回滚留下的占位不会使券码生效，核销仍须确认订单上的券码。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String reserve(Order order) {
        for (int attempt = 0; attempt < 5; attempt++) {
            String code = Integer.toString(10_000_000 + RANDOM.nextInt(90_000_000));
            try {
                routeMapper.insert(code, order.getUserId(), order.getOrderNo());
                return code;
            } catch (DuplicateKeyException ignored) {
                // 全局唯一键负责并发抢号，冲突时换一枚。
            }
        }
        throw new IllegalStateException("生成券码失败");
    }
}
