package com.locallife.order.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.OrderItem;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * 库存边界：所有对 {@code product.stock} 的写操作都从这里走。
 * <p>
 * 分库之后 {@code product} 在默认库、订单和券在分片库，扣库存和落单**不再是同一个事务**。
 * 把库存收成一个入口，是为了让「先扣后落单、失败回补、回补幂等」只在一个地方保证，
 * 而不是让下单、取消、超时、退款四条路径各写一遍。
 * <p>
 * V1 的形态：{@link #deduct} 直接扣减，{@link #confirm} 空实现，{@link #release} 直接回补。
 * V2 会在这里加 {@code inventory_reserve} 预占表和定时对账，调用方签名不变。
 * <p>
 * 已知窗口：扣库存提交后、订单落库前进程被杀，这一笔库存就找不回来了——只有 V2 的预占表能兜住。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryService {

    private final ProductMapper productMapper;

    /**
     * 扣库存，独立事务先提交。
     * <p>
     * {@code REQUIRES_NEW} 是关键：它保证扣减在看到订单落库之前就已经提交，
     * 不会因为后面订单事务回滚而一起消失（否则就是「有单没扣库存」的超卖）。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deduct(Long productId, int quantity) {
        Product product = productMapper.selectById(productId);
        if (product == null || product.getStatus() == null || product.getStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在或已下架");
        }
        if (productMapper.deductStock(productId, quantity) == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "库存不足");
        }
    }

    /**
     * 订单落库成功后确认。V1 是空操作；V2 在这里把预占行从 {@code RESERVED} 改成 {@code CONFIRMED}。
     * 保留这个调用点，是为了换实现时调用方不用改。
     */
    public void confirm(String orderNo) {
        // no-op in V1
    }

    /**
     * 回补库存。V1 直接加回去；V2 会先校验预占状态，避免重复回补。
     * <p>
     * 幂等由调用方保证：关单只认 {@code status = WAIT_PAY}，退款只认 {@code REFUNDING}，
     * 同一单只会有一个赢家走到这里。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(String orderNo, Long productId, int quantity, String reason) {
        if (productId == null || quantity <= 0) {
            return;
        }
        int rows = productMapper.restoreStock(productId, quantity);
        log.info("[库存] 回补 orderNo={} productId={} qty={} reason={} rows={}",
                orderNo, productId, quantity, reason, rows);
    }

    /**
     * 等当前事务提交后再回补。
     * <p>
     * 关单和退款的事务里还有订单状态、券状态要改（都在分片库），库存却在默认库。
     * 只有订单那边真的提交了，回补才该发生；否则订单回滚了、库存却加回去了。
     */
    public void releaseAfterCommit(String orderNo, Long productId, int quantity, String reason) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            release(orderNo, productId, quantity, reason);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    release(orderNo, productId, quantity, reason);
                } catch (RuntimeException e) {
                    // 订单已经关了，库存没退回去：V1 的已知缺口，只能靠日志和对账发现
                    log.error("[库存] 提交后回补失败 orderNo={} productId={} qty={} reason={}",
                            orderNo, productId, quantity, reason, e);
                }
            }
        });
    }

    /**
     * 多菜品回补：逐个商品登记「提交后回补」。每个商品独立回补、独立记失败日志，
     * 一件失败不会挡住其余菜品退回。明细为空时什么都不做。
     */
    public void releaseAfterCommit(String orderNo, List<OrderItem> items, String reason) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (OrderItem item : items) {
            if (item == null || item.productId() == null) {
                continue;
            }
            int quantity = item.quantity() == null ? 0 : item.quantity();
            releaseAfterCommit(orderNo, item.productId(), quantity, reason);
        }
    }
}
