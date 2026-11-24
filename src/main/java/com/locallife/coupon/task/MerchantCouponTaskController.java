package com.locallife.coupon.task;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;

/** 商家定向发券：上传 Excel、创建任务、看进度、取消。 */
@RestController
@RequestMapping("/api/merchant/coupon-tasks")
@RequiredArgsConstructor
public class MerchantCouponTaskController {

    private final CouponTaskService taskService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<CouponTask> create(
            @RequestParam Long templateId,
            @RequestParam(required = false) String title,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime scheduledAt,
            @RequestPart("file") MultipartFile file) {
        return R.ok(taskService.create(MerchantContext.merchantId(), MerchantContext.staffId(),
                templateId, title, scheduledAt, file));
    }

    @GetMapping
    public R<PageResult<CouponTask>> list(
            @RequestParam(required = false) Integer status,
            PageQuery page) {
        return R.ok(taskService.list(MerchantContext.merchantId(), status, page));
    }

    @GetMapping("/{id}")
    public R<CouponTask> detail(@PathVariable Long id) {
        return R.ok(taskService.detail(MerchantContext.merchantId(), id));
    }

    @PostMapping("/{id}/cancel")
    public R<CouponTask> cancel(@PathVariable Long id) {
        return R.ok(taskService.cancel(MerchantContext.merchantId(), id));
    }
}
