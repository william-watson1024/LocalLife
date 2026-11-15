package com.locallife.product.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.product.entity.Product;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ProductMapper extends BaseMapper<Product> {

    /**
     * 扣库存：判断和扣减在同一条 UPDATE 里，靠行锁串行化。
     * <p>
     * 「先 select 看库存够不够，再 update 扣」在并发下等于没判断——两个请求都能看到剩 1 件。
     *
     * @return 1 扣减成功；0 库存不足或商品已下架
     */
    @Update("UPDATE product SET stock = stock - #{qty}, sold_count = sold_count + #{qty} " +
            "WHERE id = #{productId} AND status = 1 AND stock >= #{qty}")
    int deductStock(@Param("productId") Long productId, @Param("qty") int qty);

    /**
     * 回补库存（取消 / 超时关单用）。
     * <p>
     * 数量必须取自订单本身：写死 +1 的话，买 3 件取消只退回 1 件，库存会慢慢漏掉。
     */
    @Update("UPDATE product SET stock = stock + #{qty}, sold_count = sold_count - #{qty} " +
            "WHERE id = #{productId}")
    int restoreStock(@Param("productId") Long productId, @Param("qty") int qty);
}
