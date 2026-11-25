package com.locallife.coupon.task;

import com.alibaba.excel.EasyExcel;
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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 商家定向发券：上传 Excel、创建任务、看进度、取消。 */
@RestController
@RequestMapping("/api/merchant/coupon-tasks")
@RequiredArgsConstructor
public class MerchantCouponTaskController {

    private final CouponTaskService taskService;
    private final CouponTaskFollowUpService followUpService;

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
        return R.ok(taskService.failures(MerchantContext.merchantId(), id, status, page));
    }

    @GetMapping("/{id}/failures/cursor")
    public R<CursorPageResult<CouponTaskFail>> failuresCursor(
            @PathVariable Long id,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String cursor,
            PageQuery page) {
        return R.ok(taskService.failuresCursor(MerchantContext.merchantId(), id, status, cursor, page));
    }

    @GetMapping("/{id}/failures/export")
    public void exportFailures(@PathVariable Long id,
                               @RequestParam(required = false) Integer status,
                               HttpServletResponse response) throws IOException {
        CouponTask task = taskService.detail(MerchantContext.merchantId(), id);
        List<CouponTaskFail> fails = taskService.allFailures(MerchantContext.merchantId(), id, status);

        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setCharacterEncoding("utf-8");
        String filename = URLEncoder.encode("定向发券失败-" + task.getTaskNo() + ".xlsx",
                StandardCharsets.UTF_8).replace("+", "%20");
        response.setHeader("Content-Disposition", "attachment;filename*=UTF-8''" + filename);

        List<List<String>> head = List.of(
                List.of("行号"), List.of("用户ID/输入值"), List.of("失败原因"),
                List.of("重试次数"), List.of("状态"), List.of("失败时间"), List.of("已解决任务"));
        List<List<Object>> rows = new ArrayList<>(fails.size());
        for (CouponTaskFail fail : fails) {
            String user = fail.getUserId() != null ? String.valueOf(fail.getUserId())
                    : (fail.getInputValue() == null ? "" : fail.getInputValue());
            rows.add(List.of(
                    fail.getRowNo() == null ? "" : fail.getRowNo(),
                    user,
                    fail.getReason() == null ? "" : fail.getReason(),
                    fail.getAttemptCount() == null ? 0 : fail.getAttemptCount(),
                    fail.getStatus() != null && fail.getStatus() == CouponTaskFail.RESOLVED
                            ? "已解决" : "待处理",
                    fail.getCreatedAt() == null ? ""
                            : fail.getCreatedAt().toString().replace('T', ' '),
                    fail.getResolvedByTaskId() == null ? ""
                            : "CT" + fail.getResolvedByTaskId()));
        }
        EasyExcel.write(response.getOutputStream()).head(head).sheet("failures").doWrite(rows);
    }
}
