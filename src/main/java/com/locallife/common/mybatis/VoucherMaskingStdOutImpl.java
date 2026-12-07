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
        if (isPreparingLine(line)) {
            // 只有 WHERE / SET 真正用到 voucher_code 的语句才需要遮参数；
            // SELECT 的列清单里出现 voucher_code 不算。
            MASK_PARAMETERS.set(VOUCHER_CONDITION.matcher(line).find());
            return s;
        }
        if (isParametersLine(line)) {
            return EIGHT_DIGITS.matcher(s).replaceAll(MASK);
        }
        if (isColumnsLine(line)) {
            rememberVoucherColumn(line);
            return s;
        }
        if (isRowLine(line)) {
            return maskRow(s);
        }
        return s;
    }

    /** {@code ==>  Preparing:}：语句准备阶段，先记下这条语句是否真的带了券码条件。 */
    private static boolean isPreparingLine(String line) {
        return isMyBatisLine(line, "==>", "Preparing:");
    }

    /** {@code ==>  Parameters:}：只有带券码条件的语句才遮参数。 */
    private static boolean isParametersLine(String line) {
        return MASK_PARAMETERS.get() && isMyBatisLine(line, "==>", "Parameters:");
    }

    /** {@code <==      Columns:}：结果集列清单，记下券码所在列。 */
    private static boolean isColumnsLine(String line) {
        return isMyBatisLine(line, "<==", "Columns:");
    }

    /** {@code <==      Row:}：结果行，按记下的列位置遮券码。 */
    private static boolean isRowLine(String line) {
        return isMyBatisLine(line, "<==", "Row:");
    }

    /** MyBatis 日志行形如 {@code ==>  Preparing: ...}，方向符号加关键字才能确定行类型。 */
    private static boolean isMyBatisLine(String line, String direction, String marker) {
        return line.startsWith(direction) && line.contains(marker);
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
