package com.locallife.coupon.seckill;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.id.CanonicalId;
import com.locallife.common.id.CanonicalIds;
import com.locallife.common.security.AbuseGuard;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponClaimMapper;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 秒杀主链路：Redis 预扣、claim 状态、补偿、库存对账。
 * <p>
 * 这里只负责「抢」和「查结果」；真正落库在 {@link SeckillClaimWriter}（consumer 调用）。
 * DB 是唯一权威：Redis 的库存/次数只是高并发下的前置闸门，任何不一致最多导致少发，
 * 不会导致超发——consumer 还要过 MySQL 条件 UPDATE 和用户计数。
 * <p>
 * claimId 一律先经过 {@link CanonicalId} 归一化后再进 Redis/MySQL，
 * 避免 Redis 大小写敏感、MySQL collation 大小写不敏感造成的「同一 ID 两个键」。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponSeckillService {

    public static final String QUEUED = "QUEUED";
    public static final String SUCCESS = "SUCCESS";
    public static final String FAILED = "FAILED";
    public static final String UNKNOWN = "UNKNOWN";

    private final StringRedisTemplate redis;
    private final CouponTemplateMapper templateMapper;
    private final CouponClaimMapper claimMapper;
    private final AbuseGuard abuseGuard;
    private final SeckillClaimPublisher publisher;
    private final SeckillTerminalService terminalService;
    private final RedisScript<Long> seckillInit;
    @SuppressWarnings("rawtypes")
    private final RedisScript<List> seckillClaim;
    private final RedisScript<Long> seckillCompensate;

    @Value("${coupon.seckill.enabled:true}")
    private boolean enabled;
    @Value("${coupon.seckill.claim-ttl-hours:168}")
    private long claimTtlHours;
    @Value("${coupon.seckill.stock-ttl-padding-hours:24}")
    private long stockTtlPaddingHours;

    // ------------------------------------------------------------------
    // 活动预热 / 清理
    // ------------------------------------------------------------------

    /** 把模板的库存、时间窗、限领和券快照写进 Redis；force 用于重新上架时覆盖旧库存。 */
    public void prepare(CouponTemplate tpl, boolean force) {
        if (tpl == null || tpl.getId() == null || !isFlash(tpl)) return;

        long now = System.currentTimeMillis();
        long start = millis(tpl.getStartAt());
        long end = millis(tpl.getEndAt());
        long expireAt = Math.max(now, end) + TimeUnit.HOURS.toMillis(stockTtlPaddingHours);
        int total = nvl(tpl.getTotalCount());
        int stock = Math.max(0, total - nvl(tpl.getIssuedCount()));
        String key = SeckillKeys.coupon(tpl.getId());

        if (force) {
            redis.delete(key);
        }
        redis.execute(seckillInit,
                List.of(key, SeckillKeys.users(tpl.getId())),
                String.valueOf(stock),
                String.valueOf(start),
                String.valueOf(end),
                String.valueOf(total),
                String.valueOf(limit(tpl)),
                tpl.getMerchantId() == null ? "" : String.valueOf(tpl.getMerchantId()),
                amount(tpl.getThresholdAmount()),
                amount(tpl.getDiscountAmount()),
                String.valueOf(nvl(tpl.getValidDays())),
                String.valueOf(expireAt));
    }

    /** 下架时只删活动快照；用户已领次数保留，重新上架后仍然限领。 */
    public void evict(Long templateId) {
        try {
            redis.delete(SeckillKeys.coupon(templateId));
        } catch (RuntimeException e) {
            log.warn("[秒杀] 清理活动缓存失败 templateId={}", templateId, e);
        }
    }

    /** 读活动快照；miss 时按需从 DB 重建。返回 null 表示不是可抢的秒杀券。 */
    public SeckillMeta readMeta(Long templateId, boolean prepareOnMiss) {
        Map<Object, Object> map = redis.opsForHash().entries(SeckillKeys.coupon(templateId));
        if (map.isEmpty()) {
            if (!prepareOnMiss) return null;
            CouponTemplate tpl = templateMapper.selectById(templateId);
            if (tpl == null || !isFlash(tpl) || tpl.getStatus() == null || tpl.getStatus() != 1) {
                return null;
            }
            prepare(tpl, false);
            map = redis.opsForHash().entries(SeckillKeys.coupon(templateId));
            if (map.isEmpty()) return null;
        }
        return parseMeta(templateId, map);
    }

    // ------------------------------------------------------------------
    // 抢券
    // ------------------------------------------------------------------

    public SeckillStartResult claim(Long userId, Long templateId, String requestId) {
        if (!enabled) {
            throw new BizException(ResultCode.BIZ_ERROR, "秒杀暂未开放");
        }
        CanonicalId claimId = requestId == null || requestId.isBlank()
                ? CanonicalId.generate()
                : CanonicalIds.required(requestId, "requestId");

        SeckillClaimState existing;
        try {
            existing = readClaim(claimId.value());
        } catch (RuntimeException e) {
            log.warn("[秒杀] 读取 claim 失败 claimId={}", claimId.value(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀服务暂不可用，请稍后再试");
        }
        if (existing != null) {
            return replay(existing, userId, templateId);
        }

        abuseGuard.checkCouponSeckill(userId);

        SeckillMeta meta;
        try {
            meta = readMeta(templateId, true);
        } catch (RuntimeException e) {
            log.warn("[秒杀] 读取活动缓存失败 templateId={}", templateId, e);
            throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀服务暂不可用，请稍后再试");
        }
        if (meta == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券不是秒杀券或已下架");
        }

        long now = System.currentTimeMillis();
        if (!meta.started(now)) {
            throw new BizException(ResultCode.BIZ_ERROR, "活动未开始");
        }
        if (meta.ended(now)) {
            throw new BizException(ResultCode.BIZ_ERROR, "活动已结束");
        }

        long[] r = runClaim(claimId, userId, templateId, meta, now);
        if (r[0] == -1) {
            // 活动 key 在读出 meta 之后被删/过期：按 DB 重建一次再试
            CouponTemplate tpl = templateMapper.selectById(templateId);
            if (tpl != null) prepare(tpl, false);
            r = runClaim(claimId, userId, templateId, meta, now);
        }

        return switch ((int) r[0]) {
            case 1 -> {
                // 预扣成功不代表这是一次新请求：claim 缓存可能被删/过期，而 MySQL 已经有终态。
                // 先回查 uk_claim_id；有终态就撤销这次预扣，按 DB 结果返回，绝不能继续发 MQ。
                CouponClaim dbClaim;
                try {
                    dbClaim = claimMapper.selectByClaimId(claimId.value());
                } catch (RuntimeException e) {
                    log.error("[秒杀] 预扣后查 DB 终态失败，撤销本次预扣 claimId={}", claimId.value(), e);
                    compensate(templateId, userId, claimId.value(), "DUP_CHECK_FAILED", "increment");
                    throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀服务暂不可用，请稍后再试");
                }
                if (dbClaim != null) {
                    yield resolveExistingAfterPreDeduct(dbClaim, claimId, userId, templateId);
                }
                SeckillClaimMessage message = new SeckillClaimMessage(
                        claimId.value(), userId, templateId, now,
                        now + TimeUnit.DAYS.toMillis(Math.max(1, meta.validDays())),
                        (int) r[2], meta.perUserLimit(), meta.merchantId(),
                        meta.thresholdAmount(), meta.discountAmount(), meta.validDays());
                yield enqueue(claimId, templateId, message, r[1]);
            }
            case 5 -> {
                SeckillClaimState state = readClaim(claimId.value());
                if (state != null) yield replay(state, userId, templateId);
                throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀服务暂不可用，请稍后再试");
            }
            case 3 -> throw new BizException(ResultCode.BIZ_ERROR, "活动未开始");
            case 4 -> throw new BizException(ResultCode.BIZ_ERROR, "活动已结束");
            case 0 -> throw new BizException(ResultCode.BIZ_ERROR, "该券已抢完");
            case 2 -> throw new BizException(ResultCode.BIZ_ERROR,
                    "最多领取 " + meta.perUserLimit() + " 张");
            default -> throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀服务暂不可用，请稍后再试");
        };
    }

    /**
     * 发 MQ 并返回 QUEUED。发送失败时先把 claim 抢成 DB 终态，再决定是否回补：
     * syncSend 超时并不代表消息没进 broker，只有确认 DB 失败终态之后才能加回库存。
     */
    private SeckillStartResult enqueue(CanonicalId claimId, Long templateId,
                                       SeckillClaimMessage message, long remaining) {
        try {
            publisher.send(message);
            return new SeckillStartResult(claimId.value(), QUEUED, templateId, null, null, remaining);
        } catch (RuntimeException e) {
            log.warn("[秒杀] MQ 发送失败，先竞争终态 templateId={} claimId={}",
                    templateId, claimId.value(), e);
            CouponClaim claim;
            try {
                claim = terminalService.markFailed(message, "SEND_FAILED");
            } catch (RuntimeException terminalFailure) {
                // 连终态都写不了：保留 QUEUED/pending，让看门狗和 consumer 去裁决；
                // 此时绝不能单方面回补 Redis，否则迟到消息落库后会多发。
                log.error("[秒杀] 发送失败后无法写终态，保留 QUEUED claimId={}",
                        claimId.value(), terminalFailure);
                throw new BizException(ResultCode.SYSTEM_ERROR, "抢购失败，请稍后重试");
            }
            finishClaim(claim, claimId.value());
            if (claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS) {
                return new SeckillStartResult(claimId.value(), SUCCESS, templateId,
                        claim.getUserCouponId(), null, remaining);
            }
            throw new BizException(ResultCode.SYSTEM_ERROR, "抢购失败，请稍后重试");
        }
    }

    /**
     * 预扣后才发现的 DB 终态：这次 Lua 不是新 claim，必须把刚扣的库存/次数还回去，
     * 再用 DB 行修正 Redis，并按 DB 结果返回。
     * <p>
     * 这里同时覆盖两种缓存缺失后的重放：
     * <ul>
     *   <li>同券同 requestId：补偿后返回原 SUCCESS/FAILED，用户限领次数不被吃掉；</li>
     *   <li>换券同 requestId：补偿新券的预扣，返回 400，新券的 pending 不会留下。</li>
     * </ul>
     */
    private SeckillStartResult resolveExistingAfterPreDeduct(CouponClaim existing, CanonicalId claimId,
                                                              Long userId, Long templateId) {
        compensate(templateId, userId, claimId.value(), "DUPLICATE", "increment");
        finishClaim(existing, claimId.value());

        if (!userId.equals(existing.getUserId())) {
            throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
        }
        if (existing.getTemplateId() != null && !existing.getTemplateId().equals(templateId)) {
            throw new BizException(ResultCode.PARAM_ERROR, "requestId 已用于其他券");
        }
        boolean success = existing.getStatus() != null && existing.getStatus() == CouponClaim.SUCCESS;
        return new SeckillStartResult(existing.getClaimId(), success ? SUCCESS : FAILED,
                existing.getTemplateId(), existing.getUserCouponId(), existing.getFailReason(),
                currentStock(templateId));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private long[] runClaim(CanonicalId claimId, Long userId, Long templateId, SeckillMeta meta, long now) {
        long activityExpire = meta.endAt() > 0 ? meta.endAt() : now + TimeUnit.DAYS.toMillis(7);
        try {
            List<?> raw = redis.execute(seckillClaim,
                    List.of(SeckillKeys.coupon(templateId),
                            SeckillKeys.users(templateId),
                            SeckillKeys.claim(claimId),
                            SeckillKeys.pending(templateId)),
                    String.valueOf(userId),
                    String.valueOf(now),
                    claimId.value(),
                    String.valueOf(templateId),
                    String.valueOf(TimeUnit.HOURS.toMillis(claimTtlHours)),
                    String.valueOf(activityExpire));
            if (raw == null || raw.size() < 3) {
                throw new IllegalStateException("秒杀脚本未返回结果");
            }
            return new long[]{asLong(raw.get(0)), asLong(raw.get(1)), asLong(raw.get(2))};
        } catch (RuntimeException e) {
            log.warn("[秒杀] Lua 预扣失败 templateId={} claimId={}", templateId, claimId, e);
            throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀服务暂不可用，请稍后再试");
        }
    }

    private SeckillStartResult replay(SeckillClaimState state, Long userId, Long templateId) {
        if (!userId.equals(state.userId())) {
            throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
        }
        if (state.templateId() != null && !state.templateId().equals(templateId)) {
            throw new BizException(ResultCode.PARAM_ERROR, "requestId 已用于其他券");
        }
        // Redis 可能因为一次失败的补偿而停在 FAILED；MySQL 的 SUCCESS 才是最终结果
        if (FAILED.equals(state.status())) {
            CouponClaim db = claimMapper.selectByClaimId(state.claimId());
            if (db != null && db.getStatus() != null && db.getStatus() == CouponClaim.SUCCESS) {
                if (!userId.equals(db.getUserId())) {
                    throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
                }
                finishClaim(db, state.claimId());
                return new SeckillStartResult(db.getClaimId(), SUCCESS, db.getTemplateId(),
                        db.getUserCouponId(), null, null);
            }
        }
        return new SeckillStartResult(state.claimId(), state.status(), state.templateId(),
                state.userCouponId(), state.reason(), null);
    }

    // ------------------------------------------------------------------
    // 状态查询
    // ------------------------------------------------------------------

    public SeckillClaimStatus status(Long userId, String claimId) {
        CanonicalId id = CanonicalIds.required(claimId, "claimId");
        SeckillClaimState state = null;
        try {
            state = readClaim(id.value());
        } catch (RuntimeException e) {
            log.warn("[秒杀] 查询 claim 缓存失败 claimId={}", id.value(), e);
        }
        if (state != null) {
            if (!userId.equals(state.userId())) {
                throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
            }
            // 与 replay 同理：FAILED 的 Redis 状态可能是补偿留下的，DB SUCCESS 优先
            if (FAILED.equals(state.status())) {
                CouponClaim db = claimMapper.selectByClaimId(state.claimId());
                if (db != null && db.getStatus() != null && db.getStatus() == CouponClaim.SUCCESS) {
                    if (!userId.equals(db.getUserId())) {
                        throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
                    }
                    return new SeckillClaimStatus(db.getClaimId(), db.getTemplateId(), SUCCESS,
                            db.getUserCouponId(), null, db.getClaimCount());
                }
            }
            return new SeckillClaimStatus(state.claimId(), state.templateId(), state.status(),
                    state.userCouponId(), state.reason(), state.claimCount());
        }

        CouponClaim claim = claimMapper.selectByClaimId(id.value());
        if (claim == null) {
            return new SeckillClaimStatus(id.value(), null, UNKNOWN, null, null, null);
        }
        if (!userId.equals(claim.getUserId())) {
            throw new BizException(ResultCode.NOT_FOUND, "领取记录不存在");
        }
        // DB 行才是权威：历史混合大小写时，返回库里实际的 claimId
        return new SeckillClaimStatus(claim.getClaimId(), claim.getTemplateId(),
                claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS ? SUCCESS : FAILED,
                claim.getUserCouponId(), claim.getFailReason(), claim.getClaimCount());
    }

    // ------------------------------------------------------------------
    // consumer 回写 / 补偿
    // ------------------------------------------------------------------

    /**
     * 按 DB 终态收尾 Redis。必须幂等：consumer、看门狗、API 失败补偿都可能对同一个 claim 调它。
     * <p>
     * 只有 DB 的 {@code coupon_claim} 已经落定 FAILED，才允许回补库存/次数；
     * 如果 DB 是 SUCCESS，说明 consumer 赢了终态竞争，绝不能回补（否则 Redis 库存会多 1）。
     */
    public void finishClaim(CouponClaim claim) {
        finishClaim(claim, claim.getClaimId());
    }

    /**
     * @param observedClaimId 本次处理时拿到的 claimId（Redis pending / 消息 / 请求参数）。
     *                        它可能和 DB 行里的 claimId 只是大小写不同；DB 行是权威，
     *                        处理完必须把 observed 的 pending 和 claim key 一起清掉，
     *                        否则会留下一条永远扫不掉的 pending。
     */
    public void finishClaim(CouponClaim claim, String observedClaimId) {
        if (claim.getStatus() != null && claim.getStatus() == CouponClaim.SUCCESS) {
            markSuccess(claim);
        } else {
            compensateIfQueued(claim);
            markFailed(claim);
        }
        if (observedClaimId != null && !observedClaimId.equals(claim.getClaimId())) {
            // 历史/别名残留：报错前可能用另一个大小写建过 claim key 和 pending member
            removePending(claim.getTemplateId(), observedClaimId);
            redis.delete(SeckillKeys.claimRaw(observedClaimId));
            log.warn("[秒杀] 清理别名终态 claimId={} authoritative={}",
                    observedClaimId, claim.getClaimId());
        }
    }

    /** consumer 落库成功：claim 置 SUCCESS，清掉可能残留的 reason，并把 pending 移走。 */
    private void markSuccess(CouponClaim claim) {
        Map<String, String> fields = new HashMap<>();
        fields.put("status", SUCCESS);
        fields.put("templateId", String.valueOf(claim.getTemplateId()));
        fields.put("userId", String.valueOf(claim.getUserId()));
        if (claim.getUserCouponId() != null) {
            fields.put("userCouponId", String.valueOf(claim.getUserCouponId()));
        }
        if (claim.getClaimCount() != null) {
            fields.put("claimCount", String.valueOf(claim.getClaimCount()));
        }
        putClaimFields(claim.getClaimId(), fields);
        // 失败终态可能留下 reason；成功终态必须清掉，否则会出现 SUCCESS + TIMEOUT
        redis.opsForHash().delete(SeckillKeys.claimRaw(claim.getClaimId()), "reason");
        removePending(claim.getTemplateId(), claim.getClaimId());
    }

    /** claim 已是失败终态：只保证 Redis 状态一致，不动库存。 */
    private void markFailed(CouponClaim claim) {
        Map<String, String> fields = new HashMap<>();
        fields.put("status", FAILED);
        fields.put("templateId", String.valueOf(claim.getTemplateId()));
        fields.put("userId", String.valueOf(claim.getUserId()));
        if (claim.getFailReason() != null) {
            fields.put("reason", claim.getFailReason());
        }
        if (claim.getClaimCount() != null) {
            fields.put("claimCount", String.valueOf(claim.getClaimCount()));
        }
        putClaimFields(claim.getClaimId(), fields);
        removePending(claim.getTemplateId(), claim.getClaimId());
    }

    /**
     * 只有 Redis claim 仍是 QUEUED 时才回补；终态直接跳过。
     * 这是「回补只发生一次」的幂等闸门：DB 终态已经决定谁赢，Redis 状态只用来判断补偿是否已执行。
     */
    private void compensateIfQueued(CouponClaim claim) {
        SeckillClaimState state = readClaim(claim.getClaimId());
        if (state == null) {
            // claim 缓存已过期：不再补偿，避免对已经处理过的 claim 二次回补；库存由对账修正
            removePending(claim.getTemplateId(), claim.getClaimId());
            return;
        }
        if (!QUEUED.equals(state.status())) {
            removePending(claim.getTemplateId(), claim.getClaimId());
            return;
        }
        compensate(claim.getTemplateId(), claim.getUserId(), claim.getClaimId(),
                claim.getFailReason() == null ? "FAILED" : claim.getFailReason(),
                stockMode(claim.getFailReason()));
    }

    private void compensate(Long templateId, Long userId, String claimId, String reason, String stockMode) {
        SeckillMeta meta = null;
        try {
            meta = readMeta(templateId, false);
        } catch (RuntimeException e) {
            log.warn("[秒杀] 补偿前读活动缓存失败 templateId={}", templateId, e);
        }
        long total = meta != null ? meta.total() : 0;
        executeCompensate(templateId, userId, claimId, total, reason, stockMode);
    }

    private void executeCompensate(Long templateId, Long userId, String claimId, long total,
                                   String reason, String stockMode) {
        redis.execute(seckillCompensate,
                List.of(SeckillKeys.coupon(templateId),
                        SeckillKeys.users(templateId),
                        SeckillKeys.claimRaw(claimId),
                        SeckillKeys.pending(templateId)),
                String.valueOf(userId),
                claimId,
                String.valueOf(total),
                reason,
                stockMode,
                String.valueOf(TimeUnit.HOURS.toMillis(claimTtlHours)));
    }

    public static String stockMode(String reason) {
        return switch (reason == null ? "" : reason) {
            case "SOLD_OUT", "ENDED", "OFF_SHELF", "NOT_STARTED", "INVALID" -> "zero";
            default -> "increment";
        };
    }

    // ------------------------------------------------------------------
    // 对账/看门狗辅助
    // ------------------------------------------------------------------

    public Set<String> overduePending(Long templateId, long cutoffMillis, int limit) {
        return redis.opsForZSet().rangeByScore(SeckillKeys.pending(templateId), 0, cutoffMillis, 0, limit);
    }

    public Long pendingCount(Long templateId) {
        return redis.opsForZSet().zCard(SeckillKeys.pending(templateId));
    }

    public SeckillClaimState claimState(String claimId) {
        return readClaim(claimId);
    }

    public Long currentStock(Long templateId) {
        Object value = redis.opsForHash().get(SeckillKeys.coupon(templateId), "stock");
        return value == null ? null : parseLong(value);
    }

    public void setStock(Long templateId, long remaining) {
        redis.opsForHash().put(SeckillKeys.coupon(templateId), "stock", String.valueOf(Math.max(0, remaining)));
    }

    public void removePending(Long templateId, String claimId) {
        redis.opsForZSet().remove(SeckillKeys.pending(templateId), claimId);
    }

    /** 清掉没有 DB 终态可对应的 claim key（历史别名/脏 pending）。 */
    public void discardClaim(String claimId) {
        redis.delete(SeckillKeys.claimRaw(claimId));
    }

    // ------------------------------------------------------------------
    // 解析
    // ------------------------------------------------------------------

    private SeckillClaimState readClaim(String claimId) {
        Map<Object, Object> map = redis.opsForHash().entries(SeckillKeys.claimRaw(claimId));
        if (map.isEmpty()) return null;
        return new SeckillClaimState(
                claimId,
                parseLong(map.get("userId")),
                parseLong(map.get("templateId")),
                map.get("status") == null ? QUEUED : String.valueOf(map.get("status")),
                map.get("reason") == null ? null : String.valueOf(map.get("reason")),
                parseLong(map.get("userCouponId")),
                parseInt(map.get("claimCount")));
    }

    private void putClaimFields(String claimId, Map<String, String> fields) {
        String key = SeckillKeys.claimRaw(claimId);
        redis.opsForHash().putAll(key, fields);
        redis.expire(key, claimTtlHours, TimeUnit.HOURS);
    }

    private SeckillMeta parseMeta(Long templateId, Map<Object, Object> map) {
        return new SeckillMeta(
                templateId,
                value(map, "stock"),
                value(map, "start"),
                value(map, "end"),
                (int) value(map, "total"),
                (int) Math.max(1, value(map, "perUserLimit")),
                parseLong(map.get("merchantId")),
                decimal(map.get("thresholdAmount")),
                decimal(map.get("discountAmount")),
                (int) Math.max(1, value(map, "validDays")));
    }

    private static long value(Map<Object, Object> map, String field) {
        Long v = parseLong(map.get(field));
        return v == null ? 0 : v;
    }

    private static Long parseLong(Object value) {
        if (value == null) return null;
        if (value instanceof Number n) return n.longValue();
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseInt(Object value) {
        Long v = parseLong(value);
        return v == null ? null : v.intValue();
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) return BigDecimal.ZERO;
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static long asLong(Object value) {
        Long v = parseLong(value);
        return v == null ? 0 : v;
    }

    private static String amount(BigDecimal value) {
        return value == null ? "0.00" : value.toPlainString();
    }

    private static long millis(LocalDateTime time) {
        return time == null ? 0 : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private static int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private static int limit(CouponTemplate tpl) {
        Integer value = tpl.getPerUserLimit();
        return value == null || value < 1 ? 1 : value;
    }

    private static boolean isFlash(CouponTemplate tpl) {
        return Integer.valueOf(2).equals(tpl.getSaleMode());
    }
}
