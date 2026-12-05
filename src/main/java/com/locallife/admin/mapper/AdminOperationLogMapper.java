package com.locallife.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.admin.entity.AdminOperationLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * 管理端操作审计日志的存取。表在 {@code ds_default}（不分片），
 * 写入只有拦截器的一次 insert，查询走 {@code AdminAuditLogService} 的条件分页。
 */
@Mapper
public interface AdminOperationLogMapper extends BaseMapper<AdminOperationLog> {
}
