package com.locallife.aftersale.controller;

import com.locallife.aftersale.service.AfterSaleTicketService;
import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户侧售后工单接口。
 * <p>
 * {@code /api/after-sales/**} 落在 C 端 {@code AuthInterceptor} 的 {@code /api/**} 范围内，
 * 未登录请求在进 Controller 前就被 401 挡掉；用户身份只从 {@link UserContext#userId()} 取，
 * 不接受请求体传 userId。
 * <p>
 * 字段边界在 Controller 的注解和 Service 各写一次：注解负责快速拒绝并给字段级文案，
 * Service 那份是直接调用时的最后一道，两处文案保持一致。
 */
@RestController
@RequestMapping("/api/after-sales/tickets")
@RequiredArgsConstructor
public class AfterSaleTicketController {

    private final AfterSaleTicketService ticketService;

    /** 提交工单：type 只 REFUND/OTHER；reason 去空白后 1-500 字。 */
    public record CreateRequest(
            @NotBlank(message = "缺少订单号")
            @Size(max = 32, message = "订单号不正确") String orderNo,
            @NotBlank(message = "请选择售后类型")
            @Pattern(regexp = "REFUND|OTHER", message = "售后类型不正确") String type,
            @NotBlank(message = "请填写售后原因")
            @Size(max = 500, message = "售后原因最多 500 字") String reason) {}

    /**
     * 提交售后工单。订单必须属于当前用户，不存在/非本人统一 404「订单不存在」；
     * 同一订单已有处理中的工单时返回 BIZ_ERROR「该订单已有处理中的售后工单」。
     */
    @PostMapping
    public R<AfterSaleTicketService.TicketView> create(@RequestBody @Valid CreateRequest req) {
        return R.ok(ticketService.create(UserContext.userId(), req.orderNo(),
                req.type(), req.reason()));
    }

    /** 本人工单分页，按创建时间倒序；空页返回 total=0。 */
    @GetMapping
    public R<PageResult<AfterSaleTicketService.TicketView>> list(PageQuery page) {
        return R.ok(ticketService.list(UserContext.userId(), page));
    }

    /** 本人工单详情；不存在或不是本人的统一 404「工单不存在」。 */
    @GetMapping("/{ticketNo}")
    public R<AfterSaleTicketService.TicketView> detail(@PathVariable String ticketNo) {
        return R.ok(ticketService.detail(UserContext.userId(), ticketNo));
    }
}
