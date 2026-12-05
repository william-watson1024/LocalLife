package com.locallife.cart.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.cart.entity.CartItem;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 购物车存取。表在默认库，一条 SQL 一次点查，不经过分片路由。
 */
@Mapper
public interface CartItemMapper extends BaseMapper<CartItem> {

    /**
     * 加购：同一 (user_id, product_id) 累加数量。
     * <p>
     * 上限写在 UPDATE 的 LEAST 里：并发加购时两个请求都先查后写也不会把数量顶过上限；
     * 正常路径由 Service 先判断并给出「最多购买 N 件」的清晰错误。
     * 用 {@code VALUES(col)} 而不是 MySQL 8.0.19+ 的别名写法，避免 ShardingSphere 5.5 解析器不识别。
     */
    @Insert("INSERT INTO cart_item " +
            "(user_id, merchant_id, product_id, quantity, created_at, updated_at) " +
            "VALUES (#{userId}, #{merchantId}, #{productId}, #{quantity}, NOW(), NOW()) " +
            "ON DUPLICATE KEY UPDATE merchant_id = VALUES(merchant_id), " +
            "quantity = LEAST(quantity + VALUES(quantity), #{maxQuantity}), " +
            "updated_at = NOW()")
    int insertOrAccumulate(@Param("userId") Long userId,
                           @Param("merchantId") Long merchantId,
                           @Param("productId") Long productId,
                           @Param("quantity") int quantity,
                           @Param("maxQuantity") int maxQuantity);

    /** 按 (user_id, product_id) 点查；购物车行只属于一个用户。 */
    @Select("SELECT * FROM cart_item WHERE user_id = #{userId} AND product_id = #{productId}")
    CartItem selectOwned(@Param("userId") Long userId, @Param("productId") Long productId);

    /** 角标总数：所有商品的件数之和，空购物车返回 0。 */
    @Select("SELECT COALESCE(SUM(quantity), 0) FROM cart_item WHERE user_id = #{userId}")
    int totalQuantity(@Param("userId") Long userId);
}
