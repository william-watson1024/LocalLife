package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.task.mapper.CouponTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 商家侧的任务读取与任务上下文：列表、详情、发券目标券校验、Excel 路径与引擎判断。
 * <p>
 * 创建在 {@link CouponTaskCreateService}，取消在 {@link CouponTaskCancelService}，
 * 失败明细在 {@link CouponTaskFailQueryService}，续传/重试在 {@link CouponTaskFollowUpService}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponTaskService {

    private final CouponTaskMapper taskMapper;
    private final CouponTemplateMapper templateMapper;
    private final CouponTaskProperties properties;

    public PageResult<CouponTask> list(Long merchantId, Integer status, PageQuery query) {
        return PageResult.of(taskMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<CouponTask>()
                        .eq(CouponTask::getMerchantId, merchantId)
                        .eq(status != null, CouponTask::getStatus, status)
                        .orderByDesc(CouponTask::getCreatedAt)
                        .orderByDesc(CouponTask::getId)));
    }

    public CouponTask detail(Long merchantId, Long taskId) {
        CouponTask task = taskMapper.selectById(taskId);
        if (task == null || !merchantId.equals(task.getMerchantId())) {
            throw new BizException(ResultCode.NOT_FOUND, "发券任务不存在");
        }
        return task;
    }

    public Path pathOf(CouponTask task) {
        return storageDir().resolve(task.getSourceFile());
    }

    public Path storageDir() {
        return Paths.get(properties.getStorageDir()).toAbsolutePath().normalize();
    }

    public boolean isV1() {
        return "v1".equalsIgnoreCase(properties.getEngine());
    }

    public Integer remainingCount(Long templateId) {
        return templateMapper.remainingCount(templateId);
    }

    public CouponTemplate requireOwnedTargetTemplate(Long merchantId, Long templateId) {
        CouponTemplate tpl = templateMapper.selectById(templateId);
        if (tpl == null || !merchantId.equals(tpl.getMerchantId())) {
            throw new BizException(ResultCode.NOT_FOUND, "优惠券不存在");
        }
        if (tpl.getStatus() == null || tpl.getStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "该券当前不可发放");
        }
        if (!Integer.valueOf(3).equals(tpl.getSaleMode())) {
            throw new BizException(ResultCode.BIZ_ERROR, "只有定向券可以创建发券任务");
        }
        return tpl;
    }
}
