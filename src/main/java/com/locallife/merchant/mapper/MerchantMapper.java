package com.locallife.merchant.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.merchant.entity.Merchant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface MerchantMapper extends BaseMapper<Merchant> {

    /**
     * 在营（平台正常且营业中）商家的全部分类，按字典序。
     * <p>
     * 分类 chip 只能从全库取：分页之后当前页可能只包含一两个品类，
     * 用 {@code new Set(records.map(...))} 在页面上算，第二页就会少几个分类。
     * 待开业/停业店铺不能污染 C 端筛选条件，因此 status 之外还要校验 open_status。
     */
    @Select("SELECT DISTINCT category FROM merchant " +
            "WHERE status = 1 AND open_status = 1 AND category IS NOT NULL AND category <> '' " +
            "ORDER BY category")
    List<String> selectCategories();
}
