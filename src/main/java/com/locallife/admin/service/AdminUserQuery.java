package com.locallife.admin.service;

/**
 * 管理端用户列表的查询条件，由 Spring 从 query string 构造绑定。
 * <p>
 * keyword 模糊匹配 phone / nickname；status 0 正常 / 1 禁用；admin 0 普通 / 1 管理员，
 * 均为空表示不筛选。取值校验与空值语义仍由 {@link AdminUserService#list} 统一执行。
 */
public record AdminUserQuery(String keyword, Integer status, Integer admin) {}
