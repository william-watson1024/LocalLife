package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.Function;

/**
 * 商家侧的失败明细查询：分页、游标分页与导出取数。
 * <p>
 * 归属校验复用 {@link CouponTaskService#detail}；游标推进规则与运营端共用
 * {@link CouponTaskFailPages}，避免两端翻页行为分叉。
 */
@Service
@RequiredArgsConstructor
public class CouponTaskFailQueryService {

    private final CouponTaskService taskService;
    private final CouponTaskFailMapper failMapper;

    /** 导出取数结果：任务号用于文件名，行明细交给 Excel 写入器。 */
    public record ExportRows(String taskNo, List<CouponTaskFail> rows) {}

    public PageResult<CouponTaskFail> failures(Long merchantId, Long taskId, Integer status,
                                               PageQuery query) {
        taskService.detail(merchantId, taskId);
        Integer target = CouponTaskFailPages.requireStatus(status);
        return PageResult.of(failMapper.selectPage(query.toPage(),
                failWrapper(taskId, target)
                        .orderByAsc(CouponTaskFail::getRowNo)
                        .orderByAsc(CouponTaskFail::getId)));
    }

    /**
     * 游标分页：按 (row_no,id) 做 keyset，首页 COUNT，后续页不再 COUNT。
     * total 为 null 表示不是首页。
     */
    public CursorPageResult<CouponTaskFail> failuresCursor(Long merchantId, Long taskId,
                                                           Integer status, String cursor,
                                                           PageQuery query) {
        taskService.detail(merchantId, taskId);
        Integer target = CouponTaskFailPages.requireStatus(status);
        return CouponTaskFailPages.cursor(failMapper, failWrapper(taskId, target), cursor, query,
                Function.identity());
    }

    public List<CouponTaskFail> allFailures(Long merchantId, Long taskId, Integer status) {
        taskService.detail(merchantId, taskId);
        Integer target = CouponTaskFailPages.requireStatus(status);
        return failMapper.selectList(failWrapper(taskId, target)
                .orderByAsc(CouponTaskFail::getRowNo)
                .orderByAsc(CouponTaskFail::getId));
    }

    /** 导出前先校验任务归属，再把任务号与明细一起交给调用方。 */
    public ExportRows export(Long merchantId, Long taskId, Integer status) {
        CouponTask task = taskService.detail(merchantId, taskId);
        return new ExportRows(task.getTaskNo(), allFailures(merchantId, taskId, status));
    }

    private LambdaQueryWrapper<CouponTaskFail> failWrapper(Long taskId, Integer status) {
        return new LambdaQueryWrapper<CouponTaskFail>()
                .eq(CouponTaskFail::getTaskId, taskId)
                .eq(status != null, CouponTaskFail::getStatus, status)
                // 待处理只看用户级失败；格式错误行（user_id 为空）在「全部」里看
                .isNotNull(status != null && status == CouponTaskFail.OPEN,
                        CouponTaskFail::getUserId);
    }
}
