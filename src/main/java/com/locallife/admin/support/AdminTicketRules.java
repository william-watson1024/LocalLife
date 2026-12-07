package com.locallife.admin.support;

import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.springframework.util.StringUtils;

/**
 * 管理端工单的参数校验规则：查询与处理共用同一套口径。
 * <p>
 * 工单号必填且不超过列宽；状态只允许实体声明的 0/1/2/3；搜索关键词去首尾空白后限长；
 * 回复去首尾空白，空白串表示清空（落库 null）。放在一处，避免列表/详情/处理三条入口
 * 对同一个字段给出不同的报错口径。
 */
public final class AdminTicketRules {

    private static final int KEYWORD_MAX_LENGTH = 64;

    private AdminTicketRules() {}

    /** 工单号：必填、去空白、不超过列宽；返回可直接落查询/更新的规范值。 */
    public static String requireTicketNo(String ticketNo) {
        if (!StringUtils.hasText(ticketNo)) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少工单号");
        }
        String no = ticketNo.trim();
        if (no.length() > AfterSaleTicket.MAX_NO_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "工单号不正确");
        }
        return no;
    }

    /** 工单状态：null 表示不过滤/不修改，非 null 必须是实体声明的状态。 */
    public static void requireStatus(Integer status) {
        if (status != null && !AfterSaleTicket.STATUSES.contains(status)) {
            throw new BizException(ResultCode.PARAM_ERROR, "工单状态不正确");
        }
    }

    /** 回复去首尾空白：null 表示不修改；空白串表示清空（落库 null）。 */
    public static String normalizeReply(String adminReply) {
        if (adminReply == null) {
            return null;
        }
        String text = adminReply.trim();
        if (text.length() > AfterSaleTicket.MAX_REPLY_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "回复内容最多 " + AfterSaleTicket.MAX_REPLY_LENGTH + " 字");
        }
        return text.isEmpty() ? null : text;
    }

    /** 搜索关键词：空值表示不过滤，去首尾空白后限长。 */
    public static String plainKeyword(String keyword) {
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
