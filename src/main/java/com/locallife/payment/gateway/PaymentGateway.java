package com.locallife.payment.gateway;

import com.locallife.order.entity.Order;

import java.util.Map;

/**
 * 支付渠道抽象。
 * <p>
 * 现在只有 mock 一个实现；接微信/支付宝时新增实现类即可，回调处理的业务逻辑不用动。
 */
public interface PaymentGateway {

    /** 渠道标识，落库用（payment_record.channel） */
    String channel();

    /** 发起支付，返回前端拉起支付所需的信息 */
    PrepayResult prepay(Order order);

    /**
     * 解析并验签回调报文。
     * 验签失败要抛异常——这是「渠道可能重试」的信号，和业务上处理不了要区分开。
     */
    CallbackMessage parseAndVerify(String body, Map<String, String> headers);
}
