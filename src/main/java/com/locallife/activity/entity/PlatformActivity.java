package com.locallife.activity.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台活动（首页 banner / 运营活动位），表在默认库 locallife，不参与分片。
 * <p>
 * 与商家侧营销活动无关：这里只存平台运营自己配置的展示位，C 端按 {@code status = 1}
 * 且当前时间落在 {@code [start_at, end_at)}（空表示不限）时展示。
 * <p>
 * status：0 草稿 / 1 上线 / 2 下线；type：BANNER / ACTIVITY。
 */
@Data
@TableName("platform_activity")
public class PlatformActivity {

    public static final String TYPE_BANNER = "BANNER";
    public static final String TYPE_ACTIVITY = "ACTIVITY";

    public static final int STATUS_DRAFT = 0;
    public static final int STATUS_ONLINE = 1;
    public static final int STATUS_OFFLINE = 2;

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 标题，1-64 个字符。 */
    private String title;
    /** 副标题，可为空，最多 128 个字符。 */
    private String subtitle;
    /** 展示图片地址，可为空。 */
    private String imageUrl;
    /** 点击跳转地址，可为空。 */
    private String linkUrl;
    /** BANNER / ACTIVITY，见 TYPE_* 常量。 */
    private String type;
    /** 展示顺序，越大越靠前，0-9999。 */
    private Integer sortNo;
    /** 0 草稿 / 1 上线 / 2 下线，见 STATUS_* 常量。 */
    private Integer status;
    /** 展示开始时间；为空表示不限制开始。 */
    private LocalDateTime startAt;
    /** 展示结束时间；为空表示不限制结束。区间为左闭右开。 */
    private LocalDateTime endAt;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
