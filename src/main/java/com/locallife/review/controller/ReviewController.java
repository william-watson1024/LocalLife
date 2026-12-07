package com.locallife.review.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.review.service.MerchantReviewRow;
import com.locallife.review.service.OrderReviewQueryService;
import com.locallife.review.service.OrderReviewRow;
import com.locallife.review.service.RatingSummary;
import com.locallife.review.service.ReviewQueryService;
import com.locallife.review.service.ReviewService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户评价接口。C 端登录：{@code /api/reviews/**} 落在 {@code AuthInterceptor} 的
 * {@code /api/**} 范围内，未登录请求在进 controller 前就被 401 挡掉。
 * <p>
 * rating / content 的边界在 controller 和 service 各写一次：controller 的注解负责快速拒绝并给出
 * 字段级文案，service 的那份是直接调用时的最后一道，两处文案保持一致。
 * 写入走 {@link ReviewService}，商家列表/汇总走 {@link ReviewQueryService}，
 * 本人订单评价走 {@link OrderReviewQueryService}。
 */
@RestController
@RequestMapping("/api/reviews")
@RequiredArgsConstructor
public class ReviewController {

    private final ReviewService reviewService;
    private final ReviewQueryService reviewQueryService;
    private final OrderReviewQueryService orderReviewQueryService;

    public record CreateReq(
            @NotBlank(message = "缺少订单号") String orderNo,
            @NotNull(message = "请选择评分")
            @Min(value = 1, message = "评分需在 1-5 星之间")
            @Max(value = 5, message = "评分需在 1-5 星之间") Integer rating,
            @Size(max = 500, message = "评价内容最多 500 字") String content) {}

    /**
     * 提交评价：订单必须属于当前用户且已核销，一单一评。
     * 返回落库后的评价行（含 id / createdAt），前端据此把按钮切成「已评价」。
     */
    @PostMapping
    public R<OrderReviewRow> create(@RequestBody @Valid CreateReq req) {
        return R.ok(reviewService.create(UserContext.userId(), req.orderNo(),
                req.rating(), req.content()));
    }

    /** 商家评价列表：按时间倒序分页，昵称已回填；商家不存在 404。 */
    @GetMapping("/merchant/{merchantId}")
    public R<PageResult<MerchantReviewRow>> merchantReviews(
            @PathVariable Long merchantId, PageQuery page) {
        return R.ok(reviewQueryService.merchantReviews(merchantId, page));
    }

    /** 商家评分汇总：{ average, count }，average 保留 1 位，无评价为 0。 */
    @GetMapping("/merchant/{merchantId}/summary")
    public R<RatingSummary> summary(@PathVariable Long merchantId) {
        return R.ok(reviewQueryService.summary(merchantId));
    }

    /**
     * 本人订单的评价：没有返回 null；订单不存在或不是本人的统一 404。
     * 订单页用它显示「已评价」并回显内容。
     */
    @GetMapping("/order/{orderNo}")
    public R<OrderReviewRow> orderReview(@PathVariable String orderNo) {
        return R.ok(orderReviewQueryService.orderReview(UserContext.userId(), orderNo));
    }
}
