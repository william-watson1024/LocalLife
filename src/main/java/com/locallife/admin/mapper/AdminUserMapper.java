package com.locallife.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.admin.entity.AdminUser;
import org.apache.ibatis.annotations.Mapper;

/**
 * 管理端账号的存取。表在 {@code ds_default}（不分片，见 sharding.yaml 的 SINGLE 列表）。
 * <p>
 * 查询入口只有 {@code AdminAuthInterceptor} 的按主键取账号，以及
 * {@code AdminAccountService} 的登录/列表/账号管理；不存在批量扫描场景。
 */
@Mapper
public interface AdminUserMapper extends BaseMapper<AdminUser> {
}
