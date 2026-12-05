package com.locallife.announcement.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.locallife.announcement.entity.PlatformAnnouncement;
import org.apache.ibatis.annotations.Mapper;

/** 平台公告：默认库单表，无分片键。 */
@Mapper
public interface PlatformAnnouncementMapper extends BaseMapper<PlatformAnnouncement> {
}
