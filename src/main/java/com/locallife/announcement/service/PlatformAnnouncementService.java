package com.locallife.announcement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.locallife.announcement.entity.PlatformAnnouncement;
import com.locallife.announcement.mapper.PlatformAnnouncementMapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 平台公告：管理端 CRUD + C 端最新公告展示。
 * <p>
 * <b>published_at 口径</b>：每次从「非已发布」进入 status=1 时写入当前时间；
 * 本来已是 1 的重复发布保留首次发布时间（幂等，不刷新排序）。
 * 下线（2）或回到草稿（0）不清空 published_at，重新发布时会写入新的发布时间。
 * <p>
 * <b>不群发站内信</b>：发布只改公告表，不给全平台用户批量写 user_notification，
 * C 端通过 {@code GET /api/announcements} 拉取即可，避免一次发布上万行写放大。
 * <p>
 * {@code PATCH /{id}} 是部分更新：null 表示不修改。
 */
@Service
@RequiredArgsConstructor
public class PlatformAnnouncementService {

    private static final int TITLE_MAX_LENGTH = 128;
    private static final int CONTENT_MAX_LENGTH = 5000;
    private static final int KEYWORD_MAX_LENGTH = 64;
    private static final int DEFAULT_LIMIT = 5;
    private static final int MAX_LIMIT = 20;

    private final PlatformAnnouncementMapper announcementMapper;

    public record CreateRequest(
            @NotBlank(message = "请输入公告标题")
            @Size(max = TITLE_MAX_LENGTH, message = "公告标题长度为 1-128 个字符") String title,
            @NotBlank(message = "请输入公告内容")
            @Size(max = CONTENT_MAX_LENGTH, message = "公告内容不能超过 5000 个字符") String content,
            @Min(value = 0, message = "公告状态不正确")
            @Max(value = 2, message = "公告状态不正确") Integer status) {}

    /** 部分更新：null 表示不修改。 */
    public record UpdateRequest(
            @Size(min = 1, max = TITLE_MAX_LENGTH, message = "公告标题长度为 1-128 个字符") String title,
            @Size(max = CONTENT_MAX_LENGTH, message = "公告内容不能超过 5000 个字符") String content,
            @Min(value = 0, message = "公告状态不正确")
            @Max(value = 2, message = "公告状态不正确") Integer status) {}

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "公告状态不正确")
            @Max(value = 2, message = "公告状态不正确") Integer status) {}

    /** C 端只暴露展示字段。 */
    public record PublicAnnouncementRow(
            Long id,
            String title,
            String content,
            LocalDateTime publishedAt) {

        static PublicAnnouncementRow of(PlatformAnnouncement announcement) {
            return new PublicAnnouncementRow(
                    announcement.getId(),
                    announcement.getTitle(),
                    announcement.getContent(),
                    announcement.getPublishedAt());
        }
    }

    /**
     * 管理端分页：status 0/1/2 可选，keyword 模糊匹配 title；按 id DESC（最新创建的在前）。
     */
    public PageResult<PlatformAnnouncement> list(Integer status, String keyword, PageQuery query) {
        requireStatus(status);
        String kw = plainKeyword(keyword);
        IPage<PlatformAnnouncement> result = announcementMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<PlatformAnnouncement>()
                        .eq(status != null, PlatformAnnouncement::getStatus, status)
                        .like(kw != null, PlatformAnnouncement::getTitle, kw)
                        .orderByDesc(PlatformAnnouncement::getId));
        return PageResult.of(result);
    }

    /**
     * 新建公告：title 1-128、content 非空且不超过 5000；status 默认 0 草稿。
     * 若创建时直接 status=1，published_at 写当前时间。
     */
    public PlatformAnnouncement create(CreateRequest req, Long createdBy) {
        String title = requireTitle(req.title());
        String content = requireContent(req.content());
        int status = req.status() == null
                ? PlatformAnnouncement.STATUS_DRAFT : req.status();
        requireStatus(status);

        PlatformAnnouncement announcement = new PlatformAnnouncement();
        announcement.setTitle(title);
        announcement.setContent(content);
        announcement.setStatus(status);
        announcement.setCreatedBy(createdBy);
        if (status == PlatformAnnouncement.STATUS_PUBLISHED) {
            announcement.setPublishedAt(LocalDateTime.now());
        }
        announcementMapper.insert(announcement);
        return announcementMapper.selectById(announcement.getId());
    }

    /**
     * 编辑公告（部分更新）。若本次把状态改为已发布，按 {@link #publishTime} 的规则写 published_at。
     */
    public PlatformAnnouncement update(Long id, UpdateRequest req) {
        PlatformAnnouncement current = requireById(id);
        LambdaUpdateWrapper<PlatformAnnouncement> wrapper =
                new LambdaUpdateWrapper<PlatformAnnouncement>()
                        .eq(PlatformAnnouncement::getId, id);
        boolean changed = false;

        if (req.title() != null) {
            wrapper.set(PlatformAnnouncement::getTitle, requireTitle(req.title()));
            changed = true;
        }
        if (req.content() != null) {
            wrapper.set(PlatformAnnouncement::getContent, requireContent(req.content()));
            changed = true;
        }
        if (req.status() != null) {
            requireStatus(req.status());
            wrapper.set(PlatformAnnouncement::getStatus, req.status());
            if (req.status() == PlatformAnnouncement.STATUS_PUBLISHED) {
                LocalDateTime publishedAt = publishTime(current);
                if (publishedAt != null) {
                    wrapper.set(PlatformAnnouncement::getPublishedAt, publishedAt);
                }
            }
            changed = true;
        }
        if (!changed) {
            throw new BizException(ResultCode.PARAM_ERROR, "没有需要修改的内容");
        }

        announcementMapper.update(null, wrapper);
        return requireById(id);
    }

    /**
     * 单独改状态：0 草稿 / 1 已发布 / 2 下线。
     * 发布时写 published_at；重复发布（已是 1）保留首次时间。
     */
    public PlatformAnnouncement updateStatus(Long id, int status) {
        requireStatus(status);
        PlatformAnnouncement current = requireById(id);

        LambdaUpdateWrapper<PlatformAnnouncement> wrapper =
                new LambdaUpdateWrapper<PlatformAnnouncement>()
                        .eq(PlatformAnnouncement::getId, id)
                        .set(PlatformAnnouncement::getStatus, status);
        if (status == PlatformAnnouncement.STATUS_PUBLISHED) {
            LocalDateTime publishedAt = publishTime(current);
            if (publishedAt != null) {
                wrapper.set(PlatformAnnouncement::getPublishedAt, publishedAt);
            }
        }
        announcementMapper.update(null, wrapper);
        return requireById(id);
    }

    /**
     * C 端最新公告：只返回 status=1，按 published_at DESC、id DESC；
     * limit 钳制在 1-20，不传默认 5。
     */
    public List<PublicAnnouncementRow> latest(Integer limit) {
        int size = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));
        return announcementMapper.selectList(new LambdaQueryWrapper<PlatformAnnouncement>()
                        .eq(PlatformAnnouncement::getStatus, PlatformAnnouncement.STATUS_PUBLISHED)
                        .orderByDesc(PlatformAnnouncement::getPublishedAt)
                        .orderByDesc(PlatformAnnouncement::getId)
                        .last("LIMIT " + size))
                .stream()
                .map(PublicAnnouncementRow::of)
                .toList();
    }

    /**
     * 计算发布时要写入的时间：
     * <ul>
     *   <li>当前已是已发布且有发布时间：返回 null，保留首次时间（重复发布幂等）；</li>
     *   <li>否则（首次发布、草稿/下线后重新发布、历史数据缺 published_at）：返回 now。</li>
     * </ul>
     */
    private static LocalDateTime publishTime(PlatformAnnouncement current) {
        boolean alreadyPublished = current.getStatus() != null
                && current.getStatus() == PlatformAnnouncement.STATUS_PUBLISHED;
        if (alreadyPublished && current.getPublishedAt() != null) {
            return null;
        }
        return LocalDateTime.now();
    }

    private PlatformAnnouncement requireById(Long id) {
        PlatformAnnouncement announcement = id == null ? null : announcementMapper.selectById(id);
        if (announcement == null) {
            throw new BizException(ResultCode.NOT_FOUND, "公告不存在");
        }
        return announcement;
    }

    private static String requireTitle(String title) {
        String value = title == null ? "" : title.trim();
        if (value.isEmpty() || value.length() > TITLE_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "公告标题长度为 1-128 个字符");
        }
        return value;
    }

    private static String requireContent(String content) {
        if (!StringUtils.hasText(content)) {
            throw new BizException(ResultCode.PARAM_ERROR, "请输入公告内容");
        }
        String value = content.trim();
        if (value.length() > CONTENT_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "公告内容不能超过 5000 个字符");
        }
        return value;
    }

    private static void requireStatus(Integer status) {
        if (status != null && status != PlatformAnnouncement.STATUS_DRAFT
                && status != PlatformAnnouncement.STATUS_PUBLISHED
                && status != PlatformAnnouncement.STATUS_OFFLINE) {
            throw new BizException(ResultCode.PARAM_ERROR, "公告状态不正确");
        }
    }

    private static String plainKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.length() > KEYWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return kw;
    }
}
