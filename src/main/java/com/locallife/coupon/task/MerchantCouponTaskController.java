package com.locallife.coupon.task;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import jakarta.servlet.http.HttpServletResponse;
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

import java.io.IOException;
import java.time.LocalDateTime;

/** 商家定向发券：上传 Excel、创建任务、看进度、取消。 */
@RestController
@RequestMapping("/api/merchant/coupon-tasks")
@RequiredArgsConstructor
public class MerchantCouponTaskController {

    private final CouponTaskService taskService;
    private final CouponTaskCreateService createService;
    private final CouponTaskCancelService cancelService;
    private final CouponTaskFailQueryService failQueryService;
    private final CouponTaskFollowUpService followUpService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<CouponTask> create(
            @RequestParam Long templateId,
            @RequestParam(required = false) String title,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime scheduledAt,
            @RequestPart("file") MultipartFile file) {
        return R.ok(createService.create(new CouponTaskCreateService.CreateCommand(
                MerchantContext.merchantId(), MerchantContext.staffId(),
                templateId, title, scheduledAt, file)));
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
        return R.ok(cancelService.cancel(MerchantContext.merchantId(), id));
    }

    @PostMapping("/{id}/continue")
    public R<CouponTask> continueTask(@PathVariable Long id) {
        return R.ok(followUpService.continueTask(MerchantContext.merchantId(),
                MerchantContext.staffId(), id));
    }

    @PostMapping("/{id}/retry-failed")
    public R<CouponTask> retryFailed(@PathVariable Long id) {
        return R.ok(followUpService.retryFailed(MerchantContext.merchantId(),
                MerchantContext.staffId(), id));
    }

    @GetMapping("/{id}/failures")
    public R<PageResult<CouponTaskFail>> failures(@PathVariable Long id,
                                                  @RequestParam(required = false) Integer status,
                                                  PageQuery page) {
        return R.ok(failQueryService.failures(MerchantContext.merchantId(), id, status, page));
    }

    @GetMapping("/{id}/failures/cursor")
    public R<CursorPageResult<CouponTaskFail>> failuresCursor(
            @PathVariable Long id,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String cursor,
            PageQuery page) {
        return R.ok(failQueryService.failuresCursor(MerchantContext.merchantId(), id, status,
                cursor, page));
    }

    @GetMapping("/{id}/failures/export")
    public void exportFailures(@PathVariable Long id,
                               @RequestParam(required = false) Integer status,
                               HttpServletResponse response) throws IOException {
        CouponTaskFailQueryService.ExportRows export =
                failQueryService.export(MerchantContext.merchantId(), id, status);
        CouponTaskFailExcelWriter.write(response, export.taskNo(), export.rows());
    }
}
