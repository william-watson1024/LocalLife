package com.locallife.review.service;

import com.locallife.review.entity.Review;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 评价列表的昵称回填。
 * <p>
 * 一页最多 100 条，一次 {@code selectByIds} 回填，不按行查库；
 * 昵称缺失的行不放进 map，由 {@link ReviewRowAssembler} 统一兜底。
 */
@Service
@RequiredArgsConstructor
public class ReviewNicknameLoader {

    private final UserMapper userMapper;

    public Map<Long, String> nicknames(List<Review> reviews) {
        if (reviews == null || reviews.isEmpty()) {
            return Map.of();
        }
        List<Long> userIds = reviews.stream()
                .map(Review::getUserId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectByIds(userIds).stream()
                .filter(u -> StringUtils.hasText(u.getNickname()))
                .collect(Collectors.toMap(User::getId, u -> u.getNickname().trim(), (a, b) -> a));
    }
}
