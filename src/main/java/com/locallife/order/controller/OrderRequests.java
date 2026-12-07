package com.locallife.order.controller;

import com.locallife.order.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * 下单与购物车结算的 HTTP 请求体。
 * <p>
 * 集中放在一个容器类里，让拆开后的报价/落单 Controller 共用同一份入参结构，
 * 避免同一份校验规则在多个类里各抄一遍。
 */
public final class OrderRequests {

    private OrderRequests() {
    }

    /**
     * quantity 只做非空兜底，上限由 Service 读配置（order.max-quantity）判断，
     * 免同一个约束在两个地方各写一遍还不一致。
     * requestId 是幂等键：前端每次进结算页生成一个，重复提交拿回同一张单。
     * expected* 是用户确认时看到的金额：Agent 传入后，Java 在扣库存的同一次事务里
     * 校验当前计算出的金额，避免报价与落库之间改价导致按未确认金额建单。
     */
    public record CreateReq(
            @NotNull(message = "缺少商品") Long productId,
            Integer quantity,
            Long userCouponId,
            @Size(max = 64, message = "幂等键过长") String requestId,
            BigDecimal expectedOriginalAmount,
            BigDecimal expectedDiscountAmount,
            BigDecimal expectedPayAmount) {}

    /**
     * 只读报价。字段统一用 userCouponId，和 create 的券参数同名，
     * 避免 Agent 把券模板 id（templateId）误传进来。
     */
    public record QuoteReq(
            @NotNull(message = "缺少商品") Long productId,
            Integer quantity,
            Long userCouponId) {}

    /** 购物车报价。merchantId 必填，items 必须同属该商家。 */
    public record CartQuoteReq(
            @NotNull(message = "缺少商家") Long merchantId,
            @NotEmpty(message = "请选择商品")
            @Size(max = OrderService.MAX_CART_LINES,
                    message = "一次最多结算 " + OrderService.MAX_CART_LINES + " 件商品")
            List<@Valid CartLineReq> items,
            Long userCouponId) {}

    /** 购物车下单：结构与单菜品下单一致，多一个 merchantId 和 items 数组。 */
    public record CartCreateReq(
            @NotNull(message = "缺少商家") Long merchantId,
            @NotEmpty(message = "请选择商品")
            @Size(max = OrderService.MAX_CART_LINES,
                    message = "一次最多结算 " + OrderService.MAX_CART_LINES + " 件商品")
            List<@Valid CartLineReq> items,
            Long userCouponId,
            @Size(max = 64, message = "幂等键过长") String requestId,
            BigDecimal expectedOriginalAmount,
            BigDecimal expectedDiscountAmount,
            BigDecimal expectedPayAmount) {}

    /** 购物车结算的一行；数量上限由 Service 读 order.max-quantity 判断。 */
    public record CartLineReq(
            @NotNull(message = "缺少商品") Long productId,
            Integer quantity) {}

    /**
     * 退款申请的可选 body。旧客户端/Agent 不传 body 时 req 为 null，
     * RefundApplication 会落到默认原因「其他」，行为与改造前一致。
     */
    public record RefundReq(
            @Pattern(regexp = "NOT_WANT|PLAN_CHANGED|WRONG_PURCHASE|OTHER",
                    message = "退款原因不正确") String reasonCode,
            @Size(max = 200, message = "退款说明不能超过 200 字") String reasonText) {}
}
