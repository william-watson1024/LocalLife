package com.locallife.cart.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 购物车行：一个用户一个商品一行。
 * <p>
 * 表在默认库（ds_default），不跟 orders 分片；{@code uk_user_product} 让同商品累加
 * 可以用 upsert 保证幂等。商品/商家名称、价格、库存都不落这里，
 * 读取时按 product_id 回查——购物车展示的是「当前」信息，不是加购时的快照。
 */
@Data
@TableName("cart_item")
public class CartItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long merchantId;
    private Long productId;
    private Integer quantity;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
