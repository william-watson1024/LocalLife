package com.locallife.coupon.task;

import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一批券的入库事务：64 个分片组放在同一个本地事务里，只提交两次（两个库）。
 * 不这么做时每个分片组各自 autocommit，64 次 fsync 就是几百毫秒到一秒多。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskCouponWriter {

    private final UserCouponMapper userCouponMapper;

    @Transactional
    public int insertAll(List<UserCoupon> coupons) {
        // 按物理分片分组：组内 user_id 同片，每组一条多行 INSERT。
        // 不要把 5,000 行塞进一条逻辑 SQL 交给 ShardingSphere 拆：实测反而更慢。
        Map<Integer, List<UserCoupon>> groups = new LinkedHashMap<>();
        for (UserCoupon coupon : coupons) {
            int shard = (int) (coupon.getUserId() % 64);
            groups.computeIfAbsent(shard, k -> new java.util.ArrayList<>()).add(coupon);
        }
        long t = System.nanoTime();
        int inserted = 0;
        for (List<UserCoupon> group : groups.values()) {
            inserted += userCouponMapper.insertBatch(group);
        }
        log.info("[定向发券V2][profile] writer groups={} rows={} cost={}ms",
                groups.size(), coupons.size(), (System.nanoTime() - t) / 1_000_000);
        return inserted;
    }
}
