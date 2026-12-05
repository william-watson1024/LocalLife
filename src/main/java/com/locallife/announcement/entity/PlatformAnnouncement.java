package com.locallife.announcement.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台公告，表在默认库 locallife，不参与分片。
 * <p>
 * status：0 草稿 / 1 已发布 / 2 下线。C 端只展示 {@code status = 1} 的公告，
 * 按 {@code published_at DESC, id DESC} 取最新几条。
 * <p>
 * <b>发布不群发站内信</b>：公告是展示型数据，发布时若给全平台用户各写一条
 * {@code user_notification}，一次发布就是上万行写放大；C 端展示接口已经能覆盖需求。
 * <p>
 * published_at 语义：首次进入「已发布」时写入；重复发布（本来已是 1）保留首次时间。
 * 下线 / 回到草稿不清空 published_at，保留历史发布时间。
 */
@Data
@TableName("platform_announcement")
public class PlatformAnnouncement {

    public static final int STATUS_DRAFT = 0;
    public static final int STATUS_PUBLISHED = 1;
    public static final int STATUS_OFFLINE = 2;

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 标题，1-128 个字符。 */
    private String title;
    /** 正文，非空且不超过 5000 个字符。 */
    private String content;
    /** 0 草稿 / 1 已发布 / 2 下线，见 STATUS_* 常量。 */
    private Integer status;
    /** 首次发布时间；未发布过为空。 */
    private LocalDateTime publishedAt;
    /** 创建人 admin_user.id；用于审计追溯，不展示真实姓名。 */
    private Long createdBy;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
