package com.locallife.common.admin;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;

import java.util.function.Function;

/**
 * 管理端 HTTP PATCH 的部分更新构造器。
 * <p>
 * 统一三件容易写错的事：
 * <ol>
 *   <li><b>null 语义</b>：请求字段为 null 表示不修改，不拼进 SET；</li>
 *   <li><b>先校验后写库</b>：非 null 的字段先经过调用方给的规则校验/归一化，再进 wrapper；</li>
 *   <li><b>changed 判定</b>：一个字段都没提交时由 {@link #changed()} 暴露，交给调用方报「没有需要修改的内容」。</li>
 * </ol>
 * 调用方只声明「哪个字段用哪条规则」，不再各自维护 boolean 累加和重复的 if。
 */
public final class AdminPatch<T> {

    private final LambdaUpdateWrapper<T> wrapper = new LambdaUpdateWrapper<>();
    private boolean changed;

    private AdminPatch() {}

    public static <T> AdminPatch<T> of() {
        return new AdminPatch<>();
    }

    /** 追加 WHERE 等值条件（通常是主键）。 */
    public AdminPatch<T> where(SFunction<T, ?> column, Object value) {
        wrapper.eq(column, value);
        return this;
    }

    /** 追加 WHERE IS NULL 条件（例如平台券的 {@code merchant_id IS NULL}）。 */
    public AdminPatch<T> whereIsNull(SFunction<T, ?> column) {
        wrapper.isNull(column);
        return this;
    }

    /**
     * 请求字段非 null 才写：先跑 normalize（校验并归一化），结果允许为 null（例如把时间清空）。
     */
    public <V> AdminPatch<T> set(SFunction<T, V> column, V requested,
                                 Function<? super V, ? extends V> normalize) {
        if (requested == null) {
            return this;
        }
        wrapper.set(column, normalize.apply(requested));
        changed = true;
        return this;
    }

    /** 无条件写字段：调用方已确认本次要改，value 允许为 null（清空该列）。 */
    public <V> AdminPatch<T> set(SFunction<T, V> column, V value) {
        wrapper.set(column, value);
        changed = true;
        return this;
    }

    public boolean changed() {
        return changed;
    }

    public LambdaUpdateWrapper<T> wrapper() {
        return wrapper;
    }
}
