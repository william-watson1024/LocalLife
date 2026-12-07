package com.locallife.notification.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * 站内通知读写的公共骨架：商户通知与用户通知除「收件人列」和实体类型外完全同构。
 * <p>
 * 子类只提供 {@link Table}（列、实体构造、幂等写入）与实体到返回值的映射，剩下的规则在这里统一维护：
 * 列表只按收件人过滤（收件人由调用方从 token 上下文取，不接受前端传参）、未读数只统计未读、
 * 标记已读保持幂等、写入尽力而为（异常只记日志）且幂等由数据库唯一键兜底。
 * <p>
 * 读取/写入都不加事务：通知是业务旁路，一条语句的成败不应该拖住主流程；
 * 需要独立事务的场景由子类在业务方法上自行声明。
 */
@Slf4j
public abstract class AbstractNotificationService<N, ROW, UNREAD> {

    /** 标题/正文的落库长度上限，两张通知表一致。 */
    protected static final int MAX_TITLE = 64;
    protected static final int MAX_CONTENT = 255;

    private final Table<N> table;
    private final Function<N, ROW> rowView;
    private final LongFunction<UNREAD> unreadView;
    private final String logTag;
    private final String ownerKey;

    protected AbstractNotificationService(Table<N> table,
                                          Function<N, ROW> rowView,
                                          LongFunction<UNREAD> unreadView,
                                          String logTag,
                                          String ownerKey) {
        this.table = table;
        this.rowView = rowView;
        this.unreadView = unreadView;
        this.logTag = logTag;
        this.ownerKey = ownerKey;
    }

    /** 按收件人分页；{@code unreadOnly} 为 true 时只看未读。 */
    public PageResult<ROW> list(Long ownerId, boolean unreadOnly, PageQuery query) {
        LambdaQueryWrapper<N> wrapper = new LambdaQueryWrapper<N>()
                .eq(table.ownerColumn(), ownerId)
                .isNull(unreadOnly, table.readAtColumn())
                .orderByDesc(table.createdAtColumn())
                .orderByDesc(table.idColumn());

        Page<N> page = query.toPage();
        IPage<N> result = table.mapper().selectPage(page, wrapper);

        Page<ROW> out = new Page<>(
                result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream()
                .map(rowView)
                .toList());
        return PageResult.of(out);
    }

    public UNREAD unreadCount(Long ownerId) {
        Long count = table.mapper().selectCount(new LambdaQueryWrapper<N>()
                .eq(table.ownerColumn(), ownerId)
                .isNull(table.readAtColumn()));
        return unreadView.apply(count == null ? 0 : count);
    }

    /** 单条已读；不存在或不是本人的统一 404，重复标记保持幂等。 */
    public void markRead(Long ownerId, Long id) {
        N row = table.mapper().selectById(id);
        if (row == null || !ownerId.equals(table.ownerColumn().apply(row))) {
            throw new BizException(ResultCode.NOT_FOUND, "通知不存在");
        }
        if (table.readAtColumn().apply(row) != null) return;

        table.mapper().update(null, new LambdaUpdateWrapper<N>()
                .eq(table.idColumn(), id)
                .eq(table.ownerColumn(), ownerId)
                .isNull(table.readAtColumn())
                .set(table.readAtColumn(), LocalDateTime.now()));
    }

    /** 收件人的全部未读置已读；没有未读时更新 0 行，不报错。 */
    public void markAllRead(Long ownerId) {
        table.mapper().update(null, new LambdaUpdateWrapper<N>()
                .eq(table.ownerColumn(), ownerId)
                .isNull(table.readAtColumn())
                .set(table.readAtColumn(), LocalDateTime.now()));
    }

    /**
     * 写一条通知。refType/refId 参与唯一键，重复事件会被空更新吞掉。
     * 标题/正文在这里统一截断；任何异常只记日志，绝不外抛。
     */
    protected void push(Long ownerId, NotificationDraft draft) {
        if (ownerId == null || draft == null || draft.type() == null) return;
        try {
            NotificationDraft prepared = new NotificationDraft(draft.type(),
                    NotificationText.cut(draft.title(), MAX_TITLE),
                    NotificationText.cut(draft.content(), MAX_CONTENT),
                    draft.refType(), draft.refId());
            int rows = table.inserter().applyAsInt(buildRow(ownerId, prepared));
            if (rows == 0) {
                log.debug("{} 重复事件已存在，跳过 {}={} type={} refType={} refId={}",
                        logTag, ownerKey, ownerId, draft.type(), draft.refType(), draft.refId());
            }
        } catch (Exception e) {
            log.error("{} 写入失败 {}={} type={} refType={} refId={}，不影响主流程",
                    logTag, ownerKey, ownerId, draft.type(), draft.refType(), draft.refId(), e);
        }
    }

    /** 按表适配器构造一行实体：收件人 + 内容字段；批量写入复用同一套字段映射。 */
    protected final N buildRow(Long ownerId, NotificationDraft draft) {
        N row = table.newRow().get();
        table.ownerSetter().accept(row, ownerId);
        table.typeSetter().accept(row, draft.type());
        table.titleSetter().accept(row, draft.title());
        table.contentSetter().accept(row, draft.content());
        table.refTypeSetter().accept(row, draft.refType());
        table.refIdSetter().accept(row, draft.refId());
        return row;
    }

    /**
     * 一张通知表的适配：列、实体构造与字段写入。
     * <p>
     * 收件人列与已读时间列既要用于查询条件（lambda 列名），也要用于读取实体字段
     * （判断通知归属、判断是否已读），所以这里传的是实体 getter，而不是字符串列名。
     */
    public record Table<E>(
            BaseMapper<E> mapper,
            SFunction<E, Long> ownerColumn,
            SFunction<E, Long> idColumn,
            SFunction<E, LocalDateTime> readAtColumn,
            SFunction<E, LocalDateTime> createdAtColumn,
            Supplier<E> newRow,
            BiConsumer<E, Long> ownerSetter,
            BiConsumer<E, String> typeSetter,
            BiConsumer<E, String> titleSetter,
            BiConsumer<E, String> contentSetter,
            BiConsumer<E, String> refTypeSetter,
            BiConsumer<E, String> refIdSetter,
            ToIntFunction<E> inserter) {}
}
