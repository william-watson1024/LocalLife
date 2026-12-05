package com.locallife.aftersale.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.aftersale.entity.AfterSaleTicket;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 售后工单的存取。表在 {@code ds_default}（不分片），点查就是一条单表 SQL。
 * <p>
 * 列表/分页走 {@link BaseMapper#selectPage}；这里的注解方法只覆盖三个固定入口：
 * 用户详情、管理端详情、提交前的「处理中工单」检查。
 */
@Mapper
public interface AfterSaleTicketMapper extends BaseMapper<AfterSaleTicket> {

    /** 管理端按工单号点查；ticket_no 唯一。 */
    @Select("SELECT * FROM after_sale_ticket WHERE ticket_no = #{ticketNo}")
    AfterSaleTicket selectByTicketNo(@Param("ticketNo") String ticketNo);

    /**
     * 用户侧按 (ticket_no, user_id) 点查：不存在与不是本人的工单在 Service 里统一成 404，
     * 不让人拿工单号试探归属。
     */
    @Select("SELECT * FROM after_sale_ticket WHERE ticket_no = #{ticketNo} AND user_id = #{userId}")
    AfterSaleTicket selectByTicketNoAndUser(@Param("ticketNo") String ticketNo,
                                            @Param("userId") Long userId);

    /**
     * 同一订单是否已有处理中的工单（status 0/1）。
     * <p>
     * 走 {@code idx_order (order_no)}；status 过滤放在回表后，因为该索引先按订单号定位，
     * 同一订单的历史工单通常只有个位数。
     */
    @Select("SELECT COUNT(*) FROM after_sale_ticket WHERE order_no = #{orderNo} AND status IN (0, 1)")
    long countActiveByOrderNo(@Param("orderNo") String orderNo);
}
