package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.user.entity.User;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V2 一批的编排状态：任务/批次/模板、暂存成员、受众数据、待发与失败、分段耗时。
 * <p>
 * 只在一次分发消息的处理内使用，包内直接读写字段：这样准备、受众筛选、预扣、
 * 结算几个协作者共享同一份状态，而不用各自重复声明这些类型或传递一长串参数。
 */
final class CouponTaskV2BatchRun {

    final CouponTask task;
    final CouponTaskBatch batch;
    final CouponTemplate tpl;
    final List<CouponTaskStageUser> staged;
    final List<CouponTaskFail> fails = new ArrayList<>();
    final List<CouponTaskStageUser> eligible = new ArrayList<>();

    /** 这批用户在本任务下的已发集合、用户快照、已领数与限领。 */
    List<Long> userIds;
    Set<Long> existing = new HashSet<>();
    Map<Long, User> users;
    Map<Long, Integer> owned;
    int limit;
    int initialExisting;

    /** 预扣数量与最终进入写券的成员；abandoned 表示台账已被看门狗结算。 */
    int reserved;
    List<CouponTaskStageUser> toIssue;
    CouponTaskV2CouponIssuer.InsertResult inserted;
    boolean abandoned;

    /** 分段耗时，用于 profile 日志。 */
    long t0;
    long tSetup;
    long tMembers;
    long tExisting;
    long tUsers;
    long tCounts;
    long tReserve;
    long tInsert;

    CouponTaskV2BatchRun(CouponTask task, CouponTaskBatch batch, CouponTemplate tpl,
                         List<CouponTaskStageUser> staged) {
        this.task = task;
        this.batch = batch;
        this.tpl = tpl;
        this.staged = staged;
    }
}
