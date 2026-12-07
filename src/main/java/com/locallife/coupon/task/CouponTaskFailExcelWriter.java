package com.locallife.coupon.task;

import com.alibaba.excel.EasyExcel;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 失败名单导出：写响应头并按行写 xlsx。
 * <p>
 * 商家端和运营端的导出接口字段完全一致，集中在这里保证两边的表头、单元格文案不漂移；
 * 调用方只负责校验权限、取任务和失败明细。
 */
final class CouponTaskFailExcelWriter {

    private static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private CouponTaskFailExcelWriter() {
    }

    static void write(HttpServletResponse response, String taskNo, List<CouponTaskFail> fails)
            throws IOException {
        response.setContentType(XLSX_CONTENT_TYPE);
        response.setCharacterEncoding("utf-8");
        response.setHeader("Content-Disposition",
                "attachment;filename*=UTF-8''" + filename("定向发券失败-" + taskNo + ".xlsx"));
        EasyExcel.write(response.getOutputStream())
                .head(head())
                .sheet("failures")
                .doWrite(rows(fails));
    }

    private static String filename(String name) {
        return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static List<List<String>> head() {
        return List.of(
                List.of("行号"), List.of("用户ID/输入值"), List.of("失败原因"),
                List.of("重试次数"), List.of("状态"), List.of("失败时间"), List.of("已解决任务"));
    }

    private static List<List<Object>> rows(List<CouponTaskFail> fails) {
        List<List<Object>> rows = new ArrayList<>(fails.size());
        for (CouponTaskFail fail : fails) {
            rows.add(row(fail));
        }
        return rows;
    }

    private static List<Object> row(CouponTaskFail fail) {
        return List.of(
                rowNoCell(fail),
                userCell(fail),
                reasonCell(fail),
                attemptCountCell(fail),
                statusCell(fail),
                createdAtCell(fail),
                resolvedTaskCell(fail));
    }

    private static Object rowNoCell(CouponTaskFail fail) {
        return fail.getRowNo() == null ? "" : fail.getRowNo();
    }

    /** 用户级失败看 userId，格式错误行没有 userId，退回原始输入值。 */
    private static Object userCell(CouponTaskFail fail) {
        if (fail.getUserId() != null) {
            return String.valueOf(fail.getUserId());
        }
        return fail.getInputValue() == null ? "" : fail.getInputValue();
    }

    private static Object reasonCell(CouponTaskFail fail) {
        return fail.getReason() == null ? "" : fail.getReason();
    }

    private static Object attemptCountCell(CouponTaskFail fail) {
        return fail.getAttemptCount() == null ? 0 : fail.getAttemptCount();
    }

    private static Object statusCell(CouponTaskFail fail) {
        return fail.getStatus() != null && fail.getStatus() == CouponTaskFail.RESOLVED
                ? "已解决" : "待处理";
    }

    private static Object createdAtCell(CouponTaskFail fail) {
        return fail.getCreatedAt() == null ? ""
                : fail.getCreatedAt().toString().replace('T', ' ');
    }

    private static Object resolvedTaskCell(CouponTaskFail fail) {
        return fail.getResolvedByTaskId() == null ? "" : "CT" + fail.getResolvedByTaskId();
    }
}
