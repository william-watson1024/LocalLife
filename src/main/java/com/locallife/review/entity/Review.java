package com.locallife.review.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户评价：订单核销后的「1-5 星 + 可选文字」，不做图片、不做商家回复。
 * <p>
 * 表在默认库 {@code ds_default}（不分片）。评价是按商家/商品跨用户查的：
 * 跟着 {@code orders} 一起分片就得在 64 张表里各建一份，商家维度的列表还会退化成全片扫描。
 * <p>
 * {@code merchant_id} / {@code product_id} 是提交时的快照——订单在分片库，
 * 读评价时不回表也能知道评价对象。唯一键 {@code uk_order} 承担「一单一评」。
 */
@Data
@TableName("review")
public class Review {

    public static final int MIN_RATING = 1;
    public static final int MAX_RATING = 5;
    /** 与 {@code content VARCHAR(500)} 对齐 */
    public static final int MAX_CONTENT_LENGTH = 500;
    /** 正常显示：C 端列表/汇总与商家评分只统计它 */
    public static final int STATUS_VISIBLE = 0;
    /** 管理端隐藏：不删除数据，只是不再展示、不参与评分 */
    public static final int STATUS_HIDDEN = 1;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String orderNo;
    private Long merchantId;
    private Long productId;
    /** 1-5 */
    private Integer rating;
    /** 可空：只打星不写文字也是合法评价，空内容统一存 null */
    private String content;
    /** 0 显示 / 1 隐藏，见 {@link #STATUS_VISIBLE} / {@link #STATUS_HIDDEN} */
    private Integer status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
