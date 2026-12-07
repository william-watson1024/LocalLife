package com.locallife.merchant.support;

import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 商家名批量回填。
 * <p>
 * 管理端列表、看板和结算账单都要在当页展示商家名：逐行 {@code selectById} 是 N+1，
 * 这里把当页行里的 merchant_id 去重后一次 {@code selectByIds}，按 id 建索引回填。
 * 商家被删时名称为 null，由调用方决定兜底文案（前端多为「商家 #id」）。
 */
@Component
@RequiredArgsConstructor
public class MerchantNameLookup {

    private final MerchantMapper merchantMapper;

    /**
     * 从当页行里取 merchant_id 批量换名称。
     *
     * @param rows           当页记录，只读取其中的商家 id
     * @param merchantIdOfRow 行的商家 id 取值函数
     * @return merchant_id → 商家名；没有可用 id 或商家不存在时为空 Map / 缺键
     */
    public <T> Map<Long, String> lookup(Collection<T> rows, Function<T, Long> merchantIdOfRow) {
        Set<Long> ids = rows.stream()
                .map(merchantIdOfRow)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName, (a, b) -> a));
    }
}
