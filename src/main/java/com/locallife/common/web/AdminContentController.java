package com.locallife.common.web;

import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.common.security.AdminGuard;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 平台内容管理控制器的公共骨架：活动、公告都是「分页 / 新建 / 编辑 / 改状态」四件套。
 * <p>
 * 路径前缀、请求 DTO 和业务实现由子类注入；管理端身份校验、分页参数与 {@link R} 包装
 * 在这里统一处理，避免每个内容域的 controller 再复制同一套端点。
 * <p>
 * 端点注解都写在本类，子类只提供业务函数；Spring MVC 会把继承来的
 * {@code @GetMapping} / {@code @PostMapping} 方法注册到子类的类级路径下，
 * 并按子类的泛型实参反序列化请求体、序列化响应。
 *
 * @param <T> 资源实体
 * @param <C> 新建请求体
 * @param <U> 编辑请求体
 * @param <S> 改状态请求体
 */
public abstract class AdminContentController<T, C, U, S> {

    private final AdminGuard adminGuard;
    private final PageOperation<T> pageOperation;
    private final Function<C, T> createOperation;
    private final BiFunction<Long, U, T> updateOperation;
    private final BiFunction<Long, S, T> updateStatusOperation;

    protected AdminContentController(AdminGuard adminGuard,
                                     PageOperation<T> pageOperation,
                                     Function<C, T> createOperation,
                                     BiFunction<Long, U, T> updateOperation,
                                     BiFunction<Long, S, T> updateStatusOperation) {
        this.adminGuard = adminGuard;
        this.pageOperation = pageOperation;
        this.createOperation = createOperation;
        this.updateOperation = updateOperation;
        this.updateStatusOperation = updateStatusOperation;
    }

    /** 分页查询：status 空为全部，keyword 模糊匹配标题。 */
    @GetMapping
    public R<PageResult<T>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword,
            PageQuery page) {
        adminGuard.require();
        return R.ok(pageOperation.apply(status, keyword, page));
    }

    /** 新建：请求体先过 Jakarta Validation。 */
    @PostMapping
    public R<T> create(@RequestBody @Valid C req) {
        adminGuard.require();
        return R.ok(createOperation.apply(req));
    }

    /** 按 id 编辑：字段为 null 表示不修改。 */
    @PatchMapping("/{id}")
    public R<T> update(@PathVariable Long id, @RequestBody @Valid U req) {
        adminGuard.require();
        return R.ok(updateOperation.apply(id, req));
    }

    /** 单独改状态。 */
    @PatchMapping("/{id}/status")
    public R<T> updateStatus(@PathVariable Long id, @RequestBody @Valid S req) {
        adminGuard.require();
        return R.ok(updateStatusOperation.apply(id, req));
    }

    /** 三参数分页查询：标准库没有现成的三参 {@link Function}。 */
    @FunctionalInterface
    protected interface PageOperation<T> {

        PageResult<T> apply(Integer status, String keyword, PageQuery page);
    }
}
