package com.locallife.common.admin;

import jakarta.validation.Constraint;
import jakarta.validation.OverridesAttribute;
import jakarta.validation.Payload;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 必填金额入参：{@code @NotNull} + {@code @DecimalMin("0.01")} + {@code @Digits(8,2)} 的固定组合。
 * <p>
 * 后台管理 DTO 的金额字段大多要同时满足「非空、不低于 0.01、最多 8 位整数 + 2 位小数」
 * 三条，分开写三个注解时同一组约束要在每个 DTO、每个金额字段上重复一遍。
 * 组合成一个注解后，字段上只声明本条金额自己的错误文案，规则只在注解里定义一次。
 * <p>
 * 每个内联约束的 message 仍可逐条覆盖：{@code requiredMessage}/{@code positiveMessage}/
 * {@code fractionMessage} 分别覆盖 {@code @NotNull}/{@code @DecimalMin}/{@code @Digits} 的默认文案。
 * 注解自带的 {@code message()} 只用于满足 Bean Validation 对约束注解的要求，不会被使用。
 */
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = {})
@NotNull
@DecimalMin("0.01")
@Digits(integer = 8, fraction = 2)
@Documented
public @interface Amount {

    /** Bean Validation 要求约束注解必须声明 message；实际文案由下面三个覆盖属性决定。 */
    String message() default "金额不合法";

    @OverridesAttribute(constraint = NotNull.class, name = "message")
    String requiredMessage() default "请输入金额";

    @OverridesAttribute(constraint = DecimalMin.class, name = "message")
    String positiveMessage() default "金额必须大于 0";

    @OverridesAttribute(constraint = Digits.class, name = "message")
    String fractionMessage() default "金额最多两位小数";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
