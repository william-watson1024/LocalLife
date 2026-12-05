package com.locallife.activity.controller;

import com.locallife.activity.service.PlatformActivityService;
import com.locallife.common.api.R;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * C 端平台活动展示。
 * <p>
 * 登录由 {@code AuthInterceptor} 统一保护（{@code /api/**}），未登录返回 401。
 * 只返回 status=1 且当前时间在展示窗口内的活动，空时间视为不限。
 */
@RestController
@RequestMapping("/api/activities")
@RequiredArgsConstructor
public class ActivityController {

    private final PlatformActivityService activityService;

    /**
     * 上线活动列表：type 可选 BANNER/ACTIVITY（不传返回全部），
     * 按 sortNo DESC、id DESC；字段 id/title/subtitle/imageUrl/linkUrl/type/startAt/endAt。
     */
    @GetMapping
    public R<List<PlatformActivityService.PublicActivityRow>> list(
            @RequestParam(required = false) String type) {
        return R.ok(activityService.listOnline(type));
    }
}
