package com.locallife.order.service;

import com.locallife.order.entity.OrderItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 下单链路的库存边界：扣减、回补与确认。
 * <p>
 * 扣减是独立事务（{@link InventoryService#deduct}），必须在落单事务之前提交；
 * 所以这里集中处理「先扣后落单、失败回补、命中幂等原单再回补」这些顺序问题，
 * 主流程只表达业务顺序，不用重复 catch。
 * <p>
 * 多菜品回补逆序逐件退，单件失败只记日志、不影响其余菜品。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderStockCoordinator {

    private final InventoryService inventoryService;

    /** 单菜品扣库存。失败直接抛出，调用方决定是否继续。 */
    public void deduct(Long productId, int quantity) {
        inventoryService.deduct(productId, quantity);
    }

    /**
     * 多菜品扣库存：按 productId 升序逐件扣，两笔并发订单锁商品行的顺序一致，不会成环。
     * 任一件失败时只回补已扣的部分，再抛原始异常；返回已扣成功、按扣减顺序排列的行，
     * 调用方在落单失败或命中幂等原单时用它逆序回补。
     */
    public List<OrderItem> deductCart(String orderNo, List<OrderItem> items) {
        List<OrderItem> deducted = new ArrayList<>(items.size());
        try {
            for (OrderItem item : sortedByProduct(items)) {
                inventoryService.deduct(item.productId(), item.quantity());
                deducted.add(item);
            }
        } catch (RuntimeException e) {
            releaseCart(orderNo, deducted, "ORDER_CREATE_FAILED");
            throw e;
        }
        return deducted;
    }

    /** 单菜品回补，但不让回补失败盖掉真正的业务异常。 */
    public void releaseQuietly(String orderNo, Long productId, int quantity, String reason) {
        try {
            inventoryService.release(orderNo, productId, quantity, reason);
        } catch (RuntimeException e) {
            log.error("[下单] 库存回补失败，需人工核对 orderNo={} productId={} qty={} reason={}",
                    orderNo, productId, quantity, reason, e);
        }
    }

    /** 多菜品回补：逆序退回，单件失败只记日志，不影响其余菜品。 */
    public void releaseCart(String orderNo, List<OrderItem> deducted, String reason) {
        for (int i = deducted.size() - 1; i >= 0; i--) {
            OrderItem item = deducted.get(i);
            releaseQuietly(orderNo, item.productId(), item.quantity(), reason);
        }
    }

    /** 订单落库成功后的库存确认；V1 为空操作，保留调用点给 V2。 */
    public void confirm(String orderNo) {
        inventoryService.confirm(orderNo);
    }

    private List<OrderItem> sortedByProduct(List<OrderItem> items) {
        List<OrderItem> ordered = new ArrayList<>(items);
        ordered.sort(Comparator.comparing(OrderItem::productId));
        return ordered;
    }
}
