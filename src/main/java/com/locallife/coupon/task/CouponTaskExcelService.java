package com.locallife.coupon.task;

import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.context.AnalysisContext;
import com.alibaba.excel.read.listener.ReadListener;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 定向发券 Excel 读写。
 * <p>
 * 只用 EasyExcel 的流式读取，不把整张表加载成 POI 对象；10 万行任务也只占一个
 * {@code Set<Long>}（去重）+ 当前行。首列是 userId，表头占第 0 行，数据行号从 1 开始。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskExcelService {

    private final CouponTaskProperties properties;

    public record InvalidRow(int rowNo, String value) {}

    public record ScanResult(int totalRows, int validUsers, int duplicateRows, int invalidRows,
                             List<InvalidRow> invalidRowsList) {}

    public record Row(int rowNo, long userId) {}

    @FunctionalInterface
    public interface RowConsumer {
        void accept(Row row);
    }

    /** 上传时预扫一遍：格式、行数、去重、非法行，超限直接拒绝。 */
    public ScanResult scan(Path file, int maxRows) {
        return scanFrom(file, 1, maxRows);
    }

    /** 继续发放/定点续传：只统计 startRow 及之后的行。 */
    public ScanResult scanFrom(Path file, int startRow, int maxRows) {
        ScanListener listener = new ScanListener(maxRows, properties.getMaxUsers(), startRow);
        try {
            EasyExcel.read(file.toFile(), listener).sheet(0).headRowNumber(1).doRead();
        } catch (RuntimeException e) {
            if (e instanceof BizException biz) throw biz;
            throw new BizException(ResultCode.PARAM_ERROR,
                    "Excel 读取失败，请确认第一个 sheet 首列是 userId");
        }
        return listener.result();
    }

    /** 执行阶段逐行读；调用方自己决定跳过 checkpoint 之前的行。 */
    public void read(Path file, RowConsumer consumer) {
        try {
            EasyExcel.read(file.toFile(), new ReadListener<Map<Integer, String>>() {
                @Override
                public void invoke(Map<Integer, String> data, AnalysisContext context) {
                    String raw = firstCell(data);
                    if (raw == null) return;
                    Long userId = parseUserId(raw);
                    if (userId == null) return;
                    consumer.accept(new Row(context.readRowHolder().getRowIndex(), userId));
                }

                @Override
                public void doAfterAllAnalysed(AnalysisContext context) {
                    // no-op
                }
            }).sheet(0).headRowNumber(1).doRead();
        } catch (RuntimeException e) {
            if (e instanceof BizException biz) throw biz;
            throw new IllegalStateException("Excel 读取失败", e);
        }
    }

    /** 失败用户重试：生成一份只含 userId 的临时 Excel。 */
    public void writeUserIds(Path file, List<Long> userIds) {
        List<List<Long>> rows = new ArrayList<>(userIds.size());
        for (Long id : userIds) rows.add(List.of(id));
        EasyExcel.write(file.toFile())
                .head(List.of(List.of("userId")))
                .sheet("users")
                .doWrite(rows);
    }

    private static String firstCell(Map<Integer, String> data) {
        if (data == null || data.isEmpty()) return null;
        String raw = data.get(0);
        if (raw == null) return null;
        raw = raw.trim();
        return raw.isEmpty() ? null : raw;
    }

    /** Excel 数字列可能给 123.0 / 1.23E+8；只接受正整数，超过 15 位要求文本格式。 */
    private static Long parseUserId(String raw) {
        String value = raw.trim();
        if (value.endsWith(".0")) value = value.substring(0, value.length() - 2);
        if (!value.matches("\\d{1,19}")) return null;
        try {
            long id = Long.parseLong(value);
            return id > 0 ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static final class ScanListener implements ReadListener<Map<Integer, String>> {
        private final int maxRows;
        private final int hardMaxRows;
        private final int startRow;
        private final Set<Long> seen = new HashSet<>();
        private final List<InvalidRow> invalid = new ArrayList<>();
        private int totalRows;
        private int duplicateRows;

        private ScanListener(int maxRows, int hardMaxRows, int startRow) {
            this.maxRows = maxRows;
            this.hardMaxRows = hardMaxRows;
            this.startRow = Math.max(1, startRow);
        }

        @Override
        public void invoke(Map<Integer, String> data, AnalysisContext context) {
            String raw = firstCell(data);
            if (raw == null) return;
            int rowNo = context.readRowHolder().getRowIndex();
            if (rowNo < startRow) return;

            totalRows++;
            if (totalRows > hardMaxRows) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "单次最多 " + hardMaxRows + " 个用户");
            }
            if (totalRows > maxRows) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "当前版本单次最多 " + maxRows + " 个用户");
            }

            Long userId = parseUserId(raw);
            if (userId == null) {
                invalid.add(new InvalidRow(rowNo, raw));
                return;
            }
            if (!seen.add(userId)) {
                duplicateRows++;
            }
        }

        @Override
        public void doAfterAllAnalysed(AnalysisContext context) {
            // no-op
        }

        private ScanResult result() {
            return new ScanResult(totalRows, seen.size(), duplicateRows, invalid.size(), invalid);
        }
    }

    /** 兼容 Excel 把一大串数字读成科学计数法的情况；这里只做展示转换。 */
    static String plain(String raw) {
        try {
            return new BigDecimal(raw).toPlainString();
        } catch (NumberFormatException e) {
            return raw;
        }
    }
}
