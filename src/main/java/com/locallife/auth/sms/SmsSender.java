package com.locallife.auth.sms;

/** 短信发送通道。当前是日志模拟，将来换真实通道只改实现类。 */
public interface SmsSender {
    void send(String phone, String code);
}