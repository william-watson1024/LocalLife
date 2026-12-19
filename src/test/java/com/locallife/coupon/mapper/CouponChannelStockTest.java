package com.locallife.coupon.mapper;

import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class CouponChannelStockTest {
    @ParameterizedTest
    @CsvSource({"deductIssuedCount,1", "deductIssuedCountForTask,3",
            "reserveIssuedCount,3", "releaseIssuedCount,3"})
    void templateStockWritesAreScopedToTheirOwnChannel(String operation, int saleMode) {
        Update update = Arrays.stream(CouponTemplateMapper.class.getMethods())
                .filter(method -> method.getName().equals(operation))
                .findFirst().orElseThrow().getAnnotation(Update.class);
        String sql = String.join(" ", update.value());
        assertThat(sql.substring(sql.indexOf("WHERE"))).containsPattern("sale_mode\\s*=\\s*" + saleMode + "\\b");
    }
}
