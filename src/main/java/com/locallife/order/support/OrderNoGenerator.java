package com.locallife.order.support;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 订单号：日期前缀 + 雪花 ID。
 * <p>
 * 日期前缀是为了排查——看一眼就知道是哪天下的单，按天归档也方便。
 * 唯一性交给雪花，不做「生成后查库看有没有重复」那种重试逻辑。
 * 总长 27 位，{@code order_no} 是 32 位。
 */
@Component
public class OrderNoGenerator {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    public String next() {
        return LocalDate.now().format(DAY) + IdWorker.getIdStr();
    }
}
