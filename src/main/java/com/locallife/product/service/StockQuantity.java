package com.locallife.product.service;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 菜品库存字段的固定校验：必填、0-999999 的整数。
 * <p>
 * 新建和编辑两个请求体对库存的要求完全一样，文案也必须一致；
 * 三个 Bean Validation 注解写两遍容易改漏一边，这里只定义一次，
 * 两个 DTO 的 stock 字段都标注 {@code @StockQuantity}。
 */
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = {})
@NotNull(message = "请输入库存")
@Min(value = 0, message = "库存不能小于 0")
@Max(value = 999999, message = "库存不能超过 999999")
@Documented
public @interface StockQuantity {

    /** Bean Validation 要求约束注解必须声明 message；实际文案由内联的三个约束决定。 */
    String message() default "库存不合法";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
