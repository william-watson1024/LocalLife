package com.locallife.announcement.controller;

import com.locallife.announcement.service.PlatformAnnouncementService;
import com.locallife.common.api.R;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * C 端平台公告展示。
 * <p>
 * 登录由 {@code AuthInterceptor} 统一保护（{@code /api/**}），未登录返回 401。
 * 只返回已发布（status=1）的公告，limit 默认 5、钳制在 1-20。
 */
@RestController
@RequestMapping("/api/announcements")
@RequiredArgsConstructor
public class AnnouncementController {

    private final PlatformAnnouncementService announcementService;

    /** 最新公告：字段 id/title/content/publishedAt，按 publishedAt DESC、id DESC。 */
    @GetMapping
    public R<List<PlatformAnnouncementService.PublicAnnouncementRow>> list(
            @RequestParam(required = false, defaultValue = "5") Integer limit) {
        return R.ok(announcementService.latest(limit));
    }
}
