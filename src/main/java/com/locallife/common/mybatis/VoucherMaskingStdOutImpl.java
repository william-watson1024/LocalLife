package com.locallife.common.mybatis;

import org.apache.ibatis.logging.stdout.StdOutImpl;

import java.util.regex.Pattern;

/**
 * SQL 日志脱敏。
 * <p>
 * {@link StdOutImpl} 会把 SQL 参数和结果行原样打到控制台，而支付回调写券码、查券码唯一性时，
 * 8 位券码就会出现在这两处。券码是用户到店消费的凭据，不能完整落进运行日志。
 * <p>
 * 只处理真正带 {@code voucher_code} 条件/赋值的语句：掩码 Parameters 里的 8 位数字；
 * 结果行则先按 Columns 找到券码所在列，只掩码那一列。字段值里带逗号导致按列切不准时，
 * 退回整行 8 位数字掩码，宁可多遮也不泄露。
 */
public class VoucherMaskingStdOutImpl extends StdOutImpl {

    private static final Pattern EIGHT_DIGITS = Pattern.compile("(?<!\\d)\\d{8}(?!\\d)");
    private static final Pattern VOUCHER_CONDITION = Pattern.compile("voucher_code\\s*=");
    private static final String MASK = "********";

    private static final ThreadLocal<Boolean> MASK_PARAMETERS = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Integer> VOUCHER_COLUMN = ThreadLocal.withInitial(() -> -1);
    private static final ThreadLocal<Integer> COLUMN_COUNT = ThreadLocal.withInitial(() -> 0);

    public VoucherMaskingStdOutImpl(String clazz) {
        super(clazz);
    }

    @Override
    public void debug(String s) {
        super.debug(mask(s));
    }

    @Override
    public void trace(String s) {
        // 结果集的 Columns / Row 走 trace，不走 debug
        super.trace(mask(s));
    }

    private String mask(String s) {
        if (s == null) {
            return null;
        }
        String line = s.stripLeading();
        if (line.startsWith("==>") && line.contains("Preparing:")) {
            // 只有 WHERE / SET 真正用到 voucher_code 的语句才需要遮参数；
            // SELECT 的列清单里出现 voucher_code 不算。
            MASK_PARAMETERS.set(VOUCHER_CONDITION.matcher(line).find());
            return s;
        }
        if (MASK_PARAMETERS.get() && line.startsWith("==>") && line.contains("Parameters:")) {
            return EIGHT_DIGITS.matcher(s).replaceAll(MASK);
        }
        if (line.startsWith("<==") && line.contains("Columns:")) {
            rememberVoucherColumn(line);
            return s;
        }
        if (line.startsWith("<==") && line.contains("Row:")) {
            return maskRow(s);
        }
        return s;
    }

    private void rememberVoucherColumn(String line) {
        int pos = line.indexOf("Columns:");
        String names = line.substring(pos + "Columns:".length()).trim();
        String[] columns = names.split(",\\s*", -1);
        int index = -1;
        for (int i = 0; i < columns.length; i++) {
            if ("voucher_code".equals(columns[i].trim())) {
                index = i;
                break;
            }
        }
        VOUCHER_COLUMN.set(index);
        COLUMN_COUNT.set(columns.length);
    }

    private String maskRow(String s) {
        int index = VOUCHER_COLUMN.get();
        int count = COLUMN_COUNT.get();
        if (index < 0) {
            return s;
        }

        int pos = s.indexOf("Row:");
        String prefix = s.substring(0, pos + "Row:".length());
        String rest = s.substring(prefix.length());
        String indent = rest.substring(0, rest.length() - rest.stripLeading().length());
        String body = rest.stripLeading();

        String[] values = body.split(",\\s*", -1);
        if (values.length == count) {
            if (EIGHT_DIGITS.matcher(values[index]).matches()) {
                values[index] = MASK;
            }
            return prefix + indent + String.join(", ", values);
        }

        // 值里本身带逗号时按列切不准，整行遮 8 位数字兜底
        return prefix + indent + EIGHT_DIGITS.matcher(body).replaceAll(MASK);
    }
}
