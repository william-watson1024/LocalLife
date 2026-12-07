package com.locallife.activity.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.locallife.activity.entity.PlatformActivity;
import com.locallife.activity.mapper.PlatformActivityMapper;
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
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 平台活动：管理端 CRUD + C 端上线展示。
 * <p>
 * 表在默认库，单表读写；C 端只认 {@code status = 1} 且当前时间落在
 * {@code [start_at, end_at)}（两端为空都表示不限），排序按 {@code sort_no DESC, id DESC}。
 * <p>
 * {@code PATCH /{id}} 是部分更新：字段传 null 表示不修改；subtitle/imageUrl/linkUrl
 * 传空串表示清空。startAt/endAt 接受 {@code yyyy-MM-dd HH:mm:ss} 或 ISO 格式，
 * 更新时传空串表示清空该时间限制。
 */
@Service
@RequiredArgsConstructor
public class PlatformActivityService {

    private static final int TITLE_MAX_LENGTH = 64;
    private static final int SUBTITLE_MAX_LENGTH = 128;
    private static final int URL_MAX_LENGTH = 255;
    private static final int KEYWORD_MAX_LENGTH = 64;
    private static final int SORT_NO_MAX = 9999;
    private static final DateTimeFormatter SPACE_DATE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> TYPES = Set.of(
            PlatformActivity.TYPE_BANNER, PlatformActivity.TYPE_ACTIVITY);

    private final PlatformActivityMapper activityMapper;

    public record CreateRequest(
            @NotBlank(message = "请输入活动标题")
            @Size(max = TITLE_MAX_LENGTH, message = "活动标题长度为 1-64 个字符") String title,
            @Size(max = SUBTITLE_MAX_LENGTH, message = "活动副标题不能超过 128 个字符") String subtitle,
            @Size(max = URL_MAX_LENGTH, message = "图片地址不能超过 255 个字符") String imageUrl,
            @Size(max = URL_MAX_LENGTH, message = "跳转地址不能超过 255 个字符") String linkUrl,
            @NotBlank(message = "请选择活动类型") String type,
            @Min(value = 0, message = "排序值不能小于 0")
            @Max(value = SORT_NO_MAX, message = "排序值不能超过 9999") Integer sortNo,
            @Min(value = 0, message = "活动状态不正确")
            @Max(value = 2, message = "活动状态不正确") Integer status,
            /* yyyy-MM-dd HH:mm:ss 或 ISO；空表示不限 */
            String startAt,
            String endAt) {}

    /** 部分更新：null 表示不修改；可选文本 / 时间传空串表示清空。 */
    public record UpdateRequest(
            @Size(min = 1, max = TITLE_MAX_LENGTH, message = "活动标题长度为 1-64 个字符") String title,
            @Size(max = SUBTITLE_MAX_LENGTH, message = "活动副标题不能超过 128 个字符") String subtitle,
            @Size(max = URL_MAX_LENGTH, message = "图片地址不能超过 255 个字符") String imageUrl,
            @Size(max = URL_MAX_LENGTH, message = "跳转地址不能超过 255 个字符") String linkUrl,
            String type,
            @Min(value = 0, message = "排序值不能小于 0")
            @Max(value = SORT_NO_MAX, message = "排序值不能超过 9999") Integer sortNo,
            @Min(value = 0, message = "活动状态不正确")
            @Max(value = 2, message = "活动状态不正确") Integer status,
            /* null=不修改，空串=清空，其余按 yyyy-MM-dd HH:mm:ss 或 ISO 解析 */
            String startAt,
            String endAt) {}

    public record UpdateStatusRequest(
            @NotNull(message = "请选择状态")
            @Min(value = 0, message = "活动状态不正确")
            @Max(value = 2, message = "活动状态不正确") Integer status) {}

    /** C 端只暴露展示需要的字段，不返回 sortNo/status/审计字段。 */
    public record PublicActivityRow(
            Long id,
            String title,
            String subtitle,
            String imageUrl,
            String linkUrl,
            String type,
            LocalDateTime startAt,
            LocalDateTime endAt) {

        static PublicActivityRow of(PlatformActivity activity) {
            return new PublicActivityRow(
                    activity.getId(),
                    activity.getTitle(),
                    activity.getSubtitle(),
                    activity.getImageUrl(),
                    activity.getLinkUrl(),
                    activity.getType(),
                    activity.getStartAt(),
                    activity.getEndAt());
        }
    }

    /**
     * 管理端分页：status 0/1/2 可选，keyword 模糊匹配 title；按 sort_no DESC、id DESC。
     */
    public PageResult<PlatformActivity> list(Integer status, String keyword, PageQuery query) {
        requireStatus(status);
        String kw = plainKeyword(keyword);
        IPage<PlatformActivity> result = activityMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<PlatformActivity>()
                        .eq(status != null, PlatformActivity::getStatus, status)
                        .like(kw != null, PlatformActivity::getTitle, kw)
                        .orderByDesc(PlatformActivity::getSortNo)
                        .orderByDesc(PlatformActivity::getId));
        return PageResult.of(result);
    }

    /**
     * 新建活动：title 1-64、type BANNER/ACTIVITY、sortNo 0-9999（默认 0）、
     * status 0/1/2（默认 0 草稿）；startAt 与 endAt 同时存在时要求 startAt &lt;= endAt。
     */
    public PlatformActivity create(CreateRequest req) {
        String title = requireTitle(req.title());
        String type = requireType(req.type());
        int sortNo = req.sortNo() == null ? 0 : req.sortNo();
        requireSortNo(sortNo);
        int status = req.status() == null ? PlatformActivity.STATUS_DRAFT : req.status();
        requireStatus(status);
        String subtitle = optionalText(req.subtitle(), SUBTITLE_MAX_LENGTH, "活动副标题");
        String imageUrl = optionalText(req.imageUrl(), URL_MAX_LENGTH, "图片地址");
        String linkUrl = optionalText(req.linkUrl(), URL_MAX_LENGTH, "跳转地址");
        LocalDateTime startAt = parseDateTime(req.startAt(), "开始时间");
        LocalDateTime endAt = parseDateTime(req.endAt(), "结束时间");
        requireWindow(startAt, endAt);

        PlatformActivity activity = new PlatformActivity();
        activity.setTitle(title);
        activity.setSubtitle(subtitle);
        activity.setImageUrl(imageUrl);
        activity.setLinkUrl(linkUrl);
        activity.setType(type);
        activity.setSortNo(sortNo);
        activity.setStatus(status);
        activity.setStartAt(startAt);
        activity.setEndAt(endAt);
        activityMapper.insert(activity);
        return activityMapper.selectById(activity.getId());
    }

    /**
     * 编辑活动（部分更新）。时间窗校验使用「修改后」的 startAt/endAt，
     * 避免只改一端时绕过 startAt &lt;= endAt。
     */
    public PlatformActivity update(Long id, UpdateRequest req) {
        PlatformActivity current = requireById(id);
        // 先解析时间：格式错误要在任何写库动作之前抛业务错误
        LocalDateTime startAt = req.startAt() == null
                ? current.getStartAt() : parseDateTime(req.startAt(), "开始时间");
        LocalDateTime endAt = req.endAt() == null
                ? current.getEndAt() : parseDateTime(req.endAt(), "结束时间");
        requireWindow(startAt, endAt);

        LambdaUpdateWrapper<PlatformActivity> wrapper = new LambdaUpdateWrapper<PlatformActivity>()
                .eq(PlatformActivity::getId, id);
        boolean changed = applyTextFields(wrapper, req);
        changed |= applyOperationFields(wrapper, req);
        changed |= applyWindowFields(wrapper, req, startAt, endAt);
        if (!changed) {
            throw new BizException(ResultCode.PARAM_ERROR, "没有需要修改的内容");
        }

        activityMapper.update(null, wrapper);
        return requireById(id);
    }

    /** 可选文本字段：null 表示不修改，空串表示清空；校验规则与新建时一致。 */
    private static boolean applyTextFields(LambdaUpdateWrapper<PlatformActivity> wrapper, UpdateRequest req) {
        boolean changed = false;
        if (req.title() != null) {
            wrapper.set(PlatformActivity::getTitle, requireTitle(req.title()));
            changed = true;
        }
        if (req.subtitle() != null) {
            wrapper.set(PlatformActivity::getSubtitle,
                    optionalText(req.subtitle(), SUBTITLE_MAX_LENGTH, "活动副标题"));
            changed = true;
        }
        if (req.imageUrl() != null) {
            wrapper.set(PlatformActivity::getImageUrl,
                    optionalText(req.imageUrl(), URL_MAX_LENGTH, "图片地址"));
            changed = true;
        }
        if (req.linkUrl() != null) {
            wrapper.set(PlatformActivity::getLinkUrl,
                    optionalText(req.linkUrl(), URL_MAX_LENGTH, "跳转地址"));
            changed = true;
        }
        return changed;
    }

    /** 类型 / 排序 / 状态：传了就必须先按新建时的规则校验，再写进更新条件。 */
    private static boolean applyOperationFields(LambdaUpdateWrapper<PlatformActivity> wrapper, UpdateRequest req) {
        boolean changed = false;
        if (req.type() != null) {
            wrapper.set(PlatformActivity::getType, requireType(req.type()));
            changed = true;
        }
        if (req.sortNo() != null) {
            requireSortNo(req.sortNo());
            wrapper.set(PlatformActivity::getSortNo, req.sortNo());
            changed = true;
        }
        if (req.status() != null) {
            requireStatus(req.status());
            wrapper.set(PlatformActivity::getStatus, req.status());
            changed = true;
        }
        return changed;
    }

    /** 时间窗两端：空串解析为 null，表示清空该端限制。 */
    private static boolean applyWindowFields(LambdaUpdateWrapper<PlatformActivity> wrapper, UpdateRequest req,
                                             LocalDateTime startAt, LocalDateTime endAt) {
        boolean changed = false;
        if (req.startAt() != null) {
            wrapper.set(PlatformActivity::getStartAt, startAt);
            changed = true;
        }
        if (req.endAt() != null) {
            wrapper.set(PlatformActivity::getEndAt, endAt);
            changed = true;
        }
        return changed;
    }

    /** 单独改状态：0 草稿 / 1 上线 / 2 下线；不存在 404「活动不存在」。 */
    public PlatformActivity updateStatus(Long id, int status) {
        requireStatus(status);
        requireById(id);
        activityMapper.update(null, new LambdaUpdateWrapper<PlatformActivity>()
                .eq(PlatformActivity::getId, id)
                .set(PlatformActivity::getStatus, status));
        return requireById(id);
    }

    /**
     * C 端上线列表：status=1 且 now 在 [startAt, endAt) 内（两端为空都不限），
     * 按 sort_no DESC、id DESC 排序。type 为空返回全部类型。
     */
    public List<PublicActivityRow> listOnline(String type) {
        String normalizedType = StringUtils.hasText(type) ? requireType(type) : null;
        LocalDateTime now = LocalDateTime.now();
        return activityMapper.selectList(new LambdaQueryWrapper<PlatformActivity>()
                        .eq(PlatformActivity::getStatus, PlatformActivity.STATUS_ONLINE)
                        .eq(normalizedType != null, PlatformActivity::getType, normalizedType)
                        .and(w -> w.isNull(PlatformActivity::getStartAt)
                                .or()
                                .le(PlatformActivity::getStartAt, now))
                        .and(w -> w.isNull(PlatformActivity::getEndAt)
                                .or()
                                .gt(PlatformActivity::getEndAt, now))
                        .orderByDesc(PlatformActivity::getSortNo)
                        .orderByDesc(PlatformActivity::getId))
                .stream()
                .map(PublicActivityRow::of)
                .toList();
    }

    private PlatformActivity requireById(Long id) {
        PlatformActivity activity = id == null ? null : activityMapper.selectById(id);
        if (activity == null) {
            throw new BizException(ResultCode.NOT_FOUND, "活动不存在");
        }
        return activity;
    }

    private static String requireTitle(String title) {
        String value = title == null ? "" : title.trim();
        if (value.isEmpty() || value.length() > TITLE_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "活动标题长度为 1-64 个字符");
        }
        return value;
    }

    private static String requireType(String type) {
        String value = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        if (!TYPES.contains(value)) {
            throw new BizException(ResultCode.PARAM_ERROR, "活动类型只能是 BANNER 或 ACTIVITY");
        }
        return value;
    }

    private static void requireSortNo(int sortNo) {
        if (sortNo < 0 || sortNo > SORT_NO_MAX) {
            throw new BizException(ResultCode.PARAM_ERROR, "排序值必须在 0-9999 之间");
        }
    }

    private static void requireStatus(Integer status) {
        if (status != null && status != PlatformActivity.STATUS_DRAFT
                && status != PlatformActivity.STATUS_ONLINE
                && status != PlatformActivity.STATUS_OFFLINE) {
            throw new BizException(ResultCode.PARAM_ERROR, "活动状态不正确");
        }
    }

    private static void requireWindow(LocalDateTime startAt, LocalDateTime endAt) {
        if (startAt != null && endAt != null && startAt.isAfter(endAt)) {
            throw new BizException(ResultCode.PARAM_ERROR, "开始时间不能晚于结束时间");
        }
    }

    /**
     * 解析管理端传的时间：兼容 {@code yyyy-MM-dd HH:mm:ss} 和 ISO-8601（前端常用两种格式）。
     * 空白表示不限制，返回 null；格式错误给 PARAM_ERROR，不交给全局异常变成 500。
     */
    private static LocalDateTime parseDateTime(String value, String fieldName) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String text = value.trim();
        try {
            return LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(text, SPACE_DATE_TIME);
            } catch (DateTimeParseException e) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        fieldName + "格式不正确，应为 yyyy-MM-dd HH:mm:ss 或 ISO 格式");
            }
        }
    }

    /** 可选文本：空白视为未填；超过长度直接拒绝，不静默截断。 */
    private static String optionalText(String value, int maxLength, String fieldName) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String text = value.trim();
        if (text.length() > maxLength) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    fieldName + "不能超过 " + maxLength + " 个字符");
        }
        return text;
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
