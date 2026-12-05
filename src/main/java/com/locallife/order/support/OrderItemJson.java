package com.locallife.order.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.entity.OrderItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 订单明细 JSON 的读写。
 * <p>
 * 明细不建表，随订单行存 {@code items_json}；旧订单这一列为空，读取时回退到
 * {@code product_id / product_title / quantity}，保证历史单、旧 Agent 和旧前端都能继续用。
 * 解析失败按「没有明细」处理并留日志，再由调用方回退摘要字段，不让一条坏 JSON 把订单详情打挂。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderItemJson {

    private static final TypeReference<List<OrderItem>> LIST_TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;

    /** 序列化；空列表返回 null，落库就是 NULL，不写 "[]"。 */
    public String write(List<OrderItem> items) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(items);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("订单明细序列化失败", e);
        }
    }

    /** 反序列化；空串/坏数据返回空列表，由调用方回退摘要字段。 */
    public List<OrderItem> read(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            List<OrderItem> items = objectMapper.readValue(json, LIST_TYPE);
            return items == null ? List.of() : items.stream().filter(this::valid).toList();
        } catch (JsonProcessingException e) {
            log.warn("[订单明细] items_json 解析失败，回退摘要字段", e);
            return List.of();
        }
    }

    /** 订单的明细：优先 items_json，旧单回退到 product_id/product_title/quantity。 */
    public List<OrderItem> resolve(Order order) {
        if (order == null) {
            return List.of();
        }
        List<OrderItem> parsed = read(order.getItemsJson());
        if (!parsed.isEmpty()) {
            return parsed;
        }
        return legacy(order.getProductId(), order.getProductTitle(), order.getQuantity(),
                order.getOriginalAmount());
    }

    /**
     * 旧单回退：只有汇总字段可用。单价按原价总额 ÷ 数量还原，
     * 金额用原价总额——优惠展示仍看订单的 discount_amount/pay_amount，明细不重复承担券。
     */
    public static List<OrderItem> legacy(Long productId, String productTitle, Integer quantity,
                                         BigDecimal originalAmount) {
        int qty = quantity == null || quantity < 1 ? 1 : quantity;
        BigDecimal total = originalAmount == null ? BigDecimal.ZERO : originalAmount;
        BigDecimal price = total.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
        return List.of(new OrderItem(productId,
                productTitle == null ? "" : productTitle, price, qty, total));
    }

    private boolean valid(OrderItem item) {
        return item != null && item.productId() != null
                && item.quantity() != null && item.quantity() > 0;
    }
}
