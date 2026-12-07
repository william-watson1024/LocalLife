package com.locallife.favorite.controller;

import com.locallife.auth.UserContext;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.R;
import com.locallife.favorite.service.FavoriteQueryService;
import com.locallife.favorite.service.FavoriteRow;
import com.locallife.favorite.service.FavoriteService;
import com.locallife.favorite.service.FavoriteStatusService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 用户收藏接口。全部走 C 端登录：user_id 只从 {@link UserContext} 取，
 * 不接受 query/body 传参，拿不到别人的 id 就看不到/改不了别人的收藏。
 * <p>
 * {@code /api/favorites/**} 落在 {@code AuthInterceptor} 的 {@code /api/**} 范围内，
 * 未登录请求在进入 controller 前就被 401 挡掉。
 * 写入走 {@link FavoriteService}，列表走 {@link FavoriteQueryService}，
 * 批量心形状态走 {@link FavoriteStatusService}。
 */
@RestController
@RequestMapping("/api/favorites")
@RequiredArgsConstructor
public class FavoriteController {

    private final FavoriteService favoriteService;
    private final FavoriteQueryService favoriteQueryService;
    private final FavoriteStatusService favoriteStatusService;

    public record AddReq(
            @NotBlank(message = "缺少收藏类型") String targetType,
            @NotNull(message = "缺少收藏目标") Long targetId) {}

    /** 收藏（幂等）：targetType 非法 400，目标不存在 404，重复收藏成功。 */
    @PostMapping
    public R<Void> add(@RequestBody @Valid AddReq req) {
        favoriteService.add(UserContext.userId(), req.targetType(), req.targetId());
        return R.ok();
    }

    /** 取消收藏（幂等）：只删本用户自己的收藏。 */
    @DeleteMapping("/{targetType}/{targetId}")
    public R<Void> remove(@PathVariable String targetType, @PathVariable Long targetId) {
        favoriteService.remove(UserContext.userId(), targetType, targetId);
        return R.ok();
    }

    /** 我的收藏列表，按收藏时间倒序；targetType 不传返回全部。 */
    @GetMapping
    public R<PageResult<FavoriteRow>> list(
            @RequestParam(required = false) String targetType,
            PageQuery page) {
        return R.ok(favoriteQueryService.list(UserContext.userId(), targetType, page));
    }

    /** 批量收藏状态：targetIds 逗号分隔，最多 100 个；非法/超限 400。 */
    @GetMapping("/status")
    public R<Map<String, Boolean>> status(@RequestParam(required = false) String targetType,
                                          @RequestParam(required = false) String targetIds) {
        return R.ok(favoriteStatusService.status(UserContext.userId(), targetType, targetIds));
    }
}
