package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.entity.AdminOperationLog;
import com.locallife.admin.mapper.AdminOperationLogMapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;

/**
 * 管理端操作审计日志：写入（拦截器调用）与查询。
 * <p>
 * 写入只做字段截断和空值处理，保证 {@code path VARCHAR(255)}、{@code query VARCHAR(1000)}、
 * {@code error_message VARCHAR(500)} 不会因为超长把整条 insert 打挂；
 * 截断按 UTF-16 安全切分，不会把代理对（emoji）切成半个字符。
 * <p>
 * 查询口径：adminId / success 精确匹配，path 模糊匹配，from/to 是 {@code created_at}
 * 的日期闭区间（to 含当天，内部转成半开区间 {@code [from 00:00, to+1 00:00)}）；
 * 排序固定 {@code created_at DESC, id DESC}，同一秒内的多条操作也有稳定顺序。
 */
@Service
@RequiredArgsConstructor
public class AdminAuditLogService {

    private static final Set<Integer> SUCCESS_FLAGS = Set.of(
            AdminOperationLog.SUCCESS, AdminOperationLog.FAILURE);
    private static final int ADMIN_NAME_MAX_LENGTH = 64;
    private static final int METHOD_MAX_LENGTH = 8;
    private static final int PATH_MAX_LENGTH = 255;
    private static final int QUERY_MAX_LENGTH = 1000;
    private static final int ERROR_MAX_LENGTH = 500;
    private static final int IP_MAX_LENGTH = 64;
    private static final int PATH_KEYWORD_MAX_LENGTH = 128;

    private final AdminOperationLogMapper logMapper;

    /** 查询行：success 转成布尔值给前端，DB 里仍是 0/1。 */
    public record AuditLogRow(
            Long id,
            Long adminId,
            String adminName,
            String method,
            String path,
            String query,
            Integer statusCode,
            boolean success,
            String errorMessage,
            String ip,
            LocalDateTime createdAt) {}

    /**
     * 写入一条审计日志，按列宽截断。adminId 为空直接跳过（没有身份的操作不记）。
     * <p>
     * 不吞异常：写库失败由调用方（拦截器）记日志，避免这里静默丢掉链路信息。
     */
    public void record(Long adminId, String adminName, String method, String path, String query,
                       Integer statusCode, boolean success, String errorMessage, String ip) {
        if (adminId == null) {
            return;
        }
        AdminOperationLog row = new AdminOperationLog();
        row.setAdminId(adminId);
        row.setAdminName(truncate(adminName, ADMIN_NAME_MAX_LENGTH));
        row.setMethod(truncate(method, METHOD_MAX_LENGTH));
        row.setPath(truncate(path, PATH_MAX_LENGTH));
        row.setQuery(truncate(query, QUERY_MAX_LENGTH));
        row.setStatusCode(statusCode);
        row.setSuccess(success ? AdminOperationLog.SUCCESS : AdminOperationLog.FAILURE);
        row.setErrorMessage(truncate(errorMessage, ERROR_MAX_LENGTH));
        row.setIp(truncate(ip, IP_MAX_LENGTH));
        row.setCreatedAt(LocalDateTime.now());
        logMapper.insert(row);
    }

    /**
     * 管理端操作日志分页。
     *
     * @param adminId 操作人，精确匹配
     * @param path    路径关键词，模糊匹配
     * @param success 1 成功 / 0 失败，为空表示全部
     * @param from    开始日期（yyyy-MM-dd，含当天）
     * @param to      结束日期（yyyy-MM-dd，含当天）
     */
    public PageResult<AuditLogRow> list(Long adminId, String path, Integer success,
                                        LocalDate from, LocalDate to, PageQuery query) {
        requireSuccess(success);
        if (from != null && to != null && from.isAfter(to)) {
            throw new BizException(ResultCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        }
        String pathKeyword = plainPath(path);

        LambdaQueryWrapper<AdminOperationLog> wrapper = new LambdaQueryWrapper<AdminOperationLog>()
                .eq(adminId != null, AdminOperationLog::getAdminId, adminId)
                .like(pathKeyword != null, AdminOperationLog::getPath, pathKeyword)
                .eq(success != null, AdminOperationLog::getSuccess, success)
                // LocalDate 的 to 是闭区间：上界取 to + 1 天 00:00 的开区间
                .ge(from != null, AdminOperationLog::getCreatedAt,
                        from == null ? null : from.atStartOfDay())
                .lt(to != null, AdminOperationLog::getCreatedAt,
                        to == null ? null : to.plusDays(1).atStartOfDay())
                .orderByDesc(AdminOperationLog::getCreatedAt)
                .orderByDesc(AdminOperationLog::getId);

        IPage<AdminOperationLog> result = logMapper.selectPage(query.toPage(), wrapper);
        Page<AuditLogRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream().map(AdminAuditLogService::toRow).toList());
        return PageResult.of(out);
    }

    private static AuditLogRow toRow(AdminOperationLog row) {
        return new AuditLogRow(
                row.getId(),
                row.getAdminId(),
                row.getAdminName(),
                row.getMethod(),
                row.getPath(),
                row.getQuery(),
                row.getStatusCode(),
                row.getSuccess() != null && row.getSuccess() == AdminOperationLog.SUCCESS,
                row.getErrorMessage(),
                row.getIp(),
                row.getCreatedAt());
    }

    private static void requireSuccess(Integer success) {
        if (success != null && !SUCCESS_FLAGS.contains(success)) {
            throw new BizException(ResultCode.PARAM_ERROR, "成功标记不正确");
        }
    }

    private static String plainPath(String path) {
        if (!StringUtils.hasText(path)) {
            return null;
        }
        String kw = path.trim();
        if (kw.length() > PATH_KEYWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "路径关键词过长");
        }
        return kw;
    }

    /** 按列宽截断；代理对不切开，避免半截字符导致 MySQL utf8mb4 编码失败。 */
    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        int end = maxLength;
        if (Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }
}
