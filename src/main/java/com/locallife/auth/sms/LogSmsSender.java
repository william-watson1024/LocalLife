package com.locallife.auth.sms;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class LogSmsSender implements SmsSender {

    @Override
    public void send(String phone, String code) {
        log.info("【模拟短信】手机号 {} 验证码 {}，5 分钟内有效", phone, code);
    }
}