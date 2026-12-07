package com.locallife.coupon.task;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * V2 分发阶段暂存的一条用户记录：Excel 行号 + userId。
 * <p>
 * Redis 批次里存的是 {@code "rowNo:userId"} 字符串，分发时先还原成这个强类型，
 * 后续筛选、写券、写失败明细都用它，避免在业务代码里反复拆字符串。
 */
record CouponTaskStageUser(int rowNo, long userId) {

    /** 解析批次暂存集合：脏 member 直接跳过，不影响其他用户。 */
    static List<CouponTaskStageUser> parseAll(Set<String> members) {
        List<CouponTaskStageUser> result = new ArrayList<>(members.size());
        for (String member : members) {
            int idx = member.indexOf(':');
            if (idx <= 0) continue;
            try {
                result.add(new CouponTaskStageUser(Integer.parseInt(member.substring(0, idx)),
                        Long.parseLong(member.substring(idx + 1))));
            } catch (NumberFormatException ignored) {
                // 脏 member 跳过，不影响其他用户
            }
        }
        return result;
    }
}
