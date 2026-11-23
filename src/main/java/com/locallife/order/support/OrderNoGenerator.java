package com.locallife.order.support;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 订单号：日期前缀 + 雪花 ID + 逻辑分片号。
 * <p>
 * 日期前缀是为了排查——看一眼就知道是哪天下的单，按天归档也方便。
 * 唯一性交给雪花，不做「生成后查库看有没有重复」那种重试逻辑。
 * <p>
 * 尾部 4 位是**逻辑分片号**（{@code user_id % 1024}），不是物理表号：
 * 支付回调、退款结算、超时关单这三个入口只有单号、没有 {@code user_id}，
 * 靠这 4 位才能算出这条数据落在哪个库哪张表。
 * <p>
 * 为什么存逻辑片而不是物理片：以后 64 片扩到 128 片时，映射从 {@code 逻辑 % 64} 改成
 * {@code 逻辑 % 128}、搬完数据就行，**历史单号一个都不用改**。存物理片就只能重编单号。
 * <p>
 * 总长 8 + 19 + 4 = 31 位，{@code order_no} 是 32 位。
 */
@Component
public class OrderNoGenerator {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 逻辑分片数，与 ShardingSphere 配置里的取模基数必须一致。 */
    public static final int LOGICAL_SHARDS = 1024;

    public String next(Long userId) {
        long logicalShard = Math.floorMod(userId == null ? 0L : userId, LOGICAL_SHARDS);
        return LocalDate.now().format(DAY) + IdWorker.getIdStr()
                + String.format("%04d", logicalShard);
    }
}
