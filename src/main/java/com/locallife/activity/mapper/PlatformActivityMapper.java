package com.locallife.activity.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.activity.entity.PlatformActivity;
import org.apache.ibatis.annotations.Mapper;

/** 平台活动：默认库单表，无分片键。 */
@Mapper
public interface PlatformActivityMapper extends BaseMapper<PlatformActivity> {
}
