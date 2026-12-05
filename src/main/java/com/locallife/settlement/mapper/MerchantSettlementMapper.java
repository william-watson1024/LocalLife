package com.locallife.settlement.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.settlement.entity.MerchantSettlement;
import com.locallife.settlement.entity.MerchantSettlementSummary;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

/**
 * 商家结算账单的存取。表在 {@code ds_default}（不分片），读写都是单表查询。
 * <p>
 * 写路径只有生成时 insert；打款是带 {@code status = 0} 条件的 update，
 * 避免重复点击把已打款账单覆盖成别的状态。
 */
@Mapper
public interface MerchantSettlementMapper extends BaseMapper<MerchantSettlement> {

    /**
     * 生成前查这一天已经有哪些商家的账单。已存在的一律跳过，
     * 这样重跑定时任务或手动补账不会覆盖已有金额（尤其是已打款的行）。
     */
    @Select("SELECT merchant_id FROM merchant_settlement WHERE period_date = #{periodDate}")
    List<Long> selectExistingMerchantIds(@Param("periodDate") LocalDate periodDate);

    /**
     * 商家结算汇总：待打款 / 已打款的笔数与应结金额。
     * 没有账单时 SUM 由 COALESCE 兜成 0，COUNT 为 0。
     */
    @Select("SELECT " +
            "COALESCE(SUM(CASE WHEN status = 0 THEN net_amount ELSE 0 END), 0) AS pending_amount, " +
            "COUNT(CASE WHEN status = 0 THEN 1 END) AS pending_count, " +
            "COALESCE(SUM(CASE WHEN status = 1 THEN net_amount ELSE 0 END), 0) AS paid_amount, " +
            "COUNT(CASE WHEN status = 1 THEN 1 END) AS paid_count " +
            "FROM merchant_settlement WHERE merchant_id = #{merchantId}")
    MerchantSettlementSummary selectMerchantSummary(@Param("merchantId") Long merchantId);
}
