package com.locallife.common.web;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 账号类请求 DTO 的共享字段约束。
 * <p>
 * 管理端账号与商户店员是两套角色枚举，取值范围不同（1-3 / 1-2），
 * 但「角色取值 + 状态 0 启用 / 1 禁用」的校验语义与提示文案完全一致。
 * 这里用组合约束收口，两个入口不再各写一遍注解组合。
 * <p>
 * 组合约束本身没有校验器（{@code validatedBy = {}}），违规由组合进来的
 * {@code @Min}/{@code @Max} 各自产出，所以 {@code message()} 只是组合约束的占位必需属性。
 * 角色和状态都允许为 null（PATCH 语义「不修改」），新建接口的「必填」由调用处的
 * {@code @NotNull} 单独声明。
 */
public final class AccountRequestConstraints {

    private AccountRequestConstraints() {}

    /** 管理端角色取值：1-3（超级管理员 / 运营 / 财务）。 */
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.ANNOTATION_TYPE, ElementType.RECORD_COMPONENT})
    @Constraint(validatedBy = {})
    @Min(value = 1, message = "角色不正确")
    @Max(value = 3, message = "角色不正确")
    public @interface AdminRole {

        String message() default "角色不正确";

        Class<?>[] groups() default {};

        Class<? extends Payload>[] payload() default {};
    }

    /** 商户店员角色取值：1-2（店长 / 店员）。 */
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.ANNOTATION_TYPE, ElementType.RECORD_COMPONENT})
    @Constraint(validatedBy = {})
    @Min(value = 1, message = "角色不正确")
    @Max(value = 2, message = "角色不正确")
    public @interface StaffRole {

        String message() default "角色不正确";

        Class<?>[] groups() default {};

        Class<? extends Payload>[] payload() default {};
    }

    /** 账号状态：可选，0 启用 / 1 禁用。 */
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.ANNOTATION_TYPE, ElementType.RECORD_COMPONENT})
    @Constraint(validatedBy = {})
    @Min(value = 0, message = "状态不正确")
    @Max(value = 1, message = "状态不正确")
    public @interface StatusFlag {

        String message() default "状态不正确";

        Class<?>[] groups() default {};

        Class<? extends Payload>[] payload() default {};
    }
}
