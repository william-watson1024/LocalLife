package com.locallife.coupon.seckill;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.Optional;
import static org.mockito.Mockito.*;

class SeckillBalancerTest {
    @ParameterizedTest @CsvSource({"31,1","32,0","64,1"})
    void coalescesDemandByTargetBucket(long user, int source) {
        var stock = mock(SeckillTransferStock.class);
        stock.lowWater = 20;
        var flow = mock(SeckillTransferFlow.class);
        var t = new SeckillTransfer("id", 7, source, 2, "PREPARED");
        when(stock.plan(7,source)).thenReturn(new SeckillTransferStock.Plan(t,"v"));
        var balance = new SeckillBalancer(stock,Optional.of(flow));
        try {
            balance.afterClaim(7,user,21);
            verifyNoInteractions(stock);
            balance.afterClaim(7,user,20);
            balance.request(7,user);
            verify(flow,timeout(1500).times(1)).start(t,"v");
        } finally {
            balance.close();
        }
    }
}
