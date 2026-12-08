package com.locallife.order.service;

import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderVoucherRouteMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;

@Slf4j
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

    /**
     * 尽力收回没有写进订单的占位号：条件更新 0 行时调用。
     * <p>
     * 独立事务提交，且失败只记日志——孤儿号不影响核销，不能因为清理失败把支付回调打挂。
     * 异常路径（无法判断更新是否已提交）不调用，宁可留号也不能删掉可能已被订单引用的号。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(String code) {
        try {
            routeMapper.deleteByCode(code);
        } catch (RuntimeException e) {
            log.warn("[支付] 释放孤儿券码失败 code={}", code, e);
        }
    }
}
