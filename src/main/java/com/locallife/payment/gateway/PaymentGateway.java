package com.locallife.payment.gateway;

import com.locallife.common.payment.PaymentOrder;
import com.locallife.payment.entity.PaymentRefund;

import java.time.LocalDate;
import java.util.List;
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
    PrepayResult prepay(PaymentOrder order);

    /**
     * 解析并验签回调报文。
     * 验签失败要抛异常——这是「渠道可能重试」的信号，和业务上处理不了要区分开。
     */
    CallbackMessage parseAndVerify(String body, Map<String, String> headers);

    /**
     * 发起退款。同一个退款单号重复提交，渠道应该返回同一笔（幂等），
     * 所以实现里要用稳定单号（我们约定 {@code RF-{refundId}}）。
     */
    RefundResult refund(PaymentRefund refund);

    /** 查询退款结果。发起时拿不到明确结果（超时 / 处理中）时用它兜底。 */
    RefundResult queryRefund(PaymentRefund refund);

    /**
     * 拉取某一天的渠道账单。
     * <p>
     * 真实渠道是「先拿下载链接、再下载 CSV」，解析成 {@link BillRow} 之后，
     * 比对逻辑就与渠道无关了。
     */
    List<BillRow> downloadBill(LocalDate date);
}
