package com.locallife.coupon.seckill;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class SeckillTransferStock {
    private final StringRedisTemplate redis;
    @Value("${coupon.seckill.transfer.tail:100}")
    private int tail;
    @Value("${coupon.seckill.transfer.low-water:20}")
    int lowWater;

    record Plan(SeckillTransfer transfer, String epoch) {}
    private static final DefaultRedisScript<String> SCRIPT = new DefaultRedisScript<>();
    static {
        SCRIPT.setLocation(new ClassPathResource("lua/seckill_transfer.lua"));
        SCRIPT.setResultType(String.class);
    }

    Plan plan(long template, int source) {
        var id = UUID.randomUUID().toString();
        String[] result = execute("plan", new SeckillTransfer(id, template, source, 0, "PREPARED"), "")
                .split("[|]", 2);
        int amount = Integer.parseInt(result[0]);
        return amount == 0 ? null : new Plan(
                new SeckillTransfer(id, template, source, amount, "PREPARED"), result[1]);
    }

    boolean freeze(SeckillTransfer t, String epoch) {
        return "1".equals(execute("freeze", t, epoch));
    }

    void settle(SeckillTransfer t, boolean confirmed) {
        if (!"1".equals(execute(confirmed ? "confirm" : "cancel", t, ""))) {
            throw new IllegalStateException("调拨结算失败");
        }
    }

    private String execute(String action, SeckillTransfer t, String epoch) {
        String result = redis.execute(SCRIPT, List.of(SeckillKeys.coupon(t.templateId())),
                action, String.valueOf(t.source()), t.transferId(), String.valueOf(t.amount()), epoch,
                String.valueOf(Math.max(2, tail)), String.valueOf(Math.max(0, lowWater)),
                String.valueOf(System.currentTimeMillis()), UUID.randomUUID().toString());
        if (result == null) throw new IllegalStateException("调拨脚本无返回值");
        return result;
    }
}
