package com.locallife.order.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.order.aftersale.AfterSaleService;
import com.locallife.order.entity.Order;
import com.locallife.order.service.OrderCreationGateway;
import com.locallife.order.service.OrderQueryService;
import com.locallife.order.service.OrderSearchService;
import com.locallife.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户订单查询：我的订单、历史搜索、详情、到店券、幂等键找回与售后进度。
 * <p>
 * 全部是只读接口，路径与返回结构保持 {@code /api/orders} 原有契约。
 */
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderQueryController {

    private final OrderQueryService orderQueryService;
    private final OrderSearchService orderSearchService;
    private final OrderCreationGateway orderCreationGateway;
    private final AfterSaleService afterSaleService;

    @GetMapping("/mine")
    public R<PageResult<Order>> mine(@RequestParam(required = false) Integer status, PageQuery page) {
        return R.ok(orderQueryService.myOrders(UserContext.userId(), status, page));
    }

    /** Agent 查历史购买记录：先筛选再分页，结果不包含券码。 */
    @GetMapping("/mine/search")
    public R<PageResult<OrderService.OrderSearchItem>> searchMine(
            @ModelAttribute OrderSearchService.OrderSearchQuery query, PageQuery page) {
        return R.ok(orderSearchService.searchMyOrders(UserContext.userId(), query, page));
    }

    /**
     * 按幂等键找回订单。建单请求超时但可能已落库时，Agent 用它判断要不要把
     * 待确认动作标成已执行；只返回 orderNo/金额等白名单字段，不返回券码。
     */
    @GetMapping("/by-request/{requestId}")
    public R<OrderCreationGateway.OrderRef> byRequest(@PathVariable String requestId) {
        return R.ok(orderCreationGateway.findByRequest(UserContext.userId(), requestId));
    }

    @GetMapping("/{orderNo}")
    public R<Order> detail(@PathVariable String orderNo) {
        return R.ok(orderQueryService.detail(UserContext.userId(), orderNo));
    }

    @GetMapping("/{orderNo}/voucher")
    public R<OrderService.Voucher> voucher(@PathVariable String orderNo) {
        return R.ok(orderQueryService.voucher(UserContext.userId(), orderNo));
    }

    /**
     * 用户售后进度：订单归属校验后返回最新用户退款单、用户填写的原因和时间线。
     * 不存在或不是本人的订单统一 404，不区分「单号不存在」与「不是你的单」。
     */
    @GetMapping("/{orderNo}/after-sale")
    public R<AfterSaleService.AfterSaleView> afterSale(@PathVariable String orderNo) {
        return R.ok(afterSaleService.afterSale(UserContext.userId(), orderNo));
    }
}
