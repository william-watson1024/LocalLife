package com.locallife.user.support;

import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 用户信息的批量回填。
 * <p>
 * 管理端列表/详情要展示用户昵称（订单列表还要脱敏手机号）：逐行 {@code selectById} 是 N+1，
 * 这里把当页行里的 user_id 去重后一次 {@code selectByIds}，按 id 建索引回填。
 * 用户被删时索引里没有对应键，由调用方决定展示兜底文案。
 */
@Component
@RequiredArgsConstructor
public class UserLookup {

    private final UserMapper userMapper;

    /**
     * 从当页行里取 user_id 批量取用户。
     *
     * @param rows        当页记录，只读取其中的用户 id
     * @param userIdOfRow 行的用户 id 取值函数
     * @return user_id → 用户；没有可用 id 或用户不存在时为空 Map / 缺键
     */
    public <T> Map<Long, User> byIds(Collection<T> rows, Function<T, Long> userIdOfRow) {
        Set<Long> ids = ids(rows, userIdOfRow);
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(User::getId, user -> user, (a, b) -> a));
    }

    /**
     * 从当页行里取 user_id 批量取昵称：空昵称视为缺失（不套「匿名用户」），
     * 由调用方决定展示兜底文案。
     */
    public <T> Map<Long, String> nicknames(Collection<T> rows, Function<T, Long> userIdOfRow) {
        Set<Long> ids = ids(rows, userIdOfRow);
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectByIds(ids).stream()
                .filter(u -> StringUtils.hasText(u.getNickname()))
                .collect(Collectors.toMap(User::getId, u -> u.getNickname().trim(), (a, b) -> a));
    }

    private static <T> Set<Long> ids(Collection<T> rows, Function<T, Long> userIdOfRow) {
        return rows.stream()
                .map(userIdOfRow)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }
}
