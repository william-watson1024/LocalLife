package com.locallife.admin.support;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.locallife.admin.service.AdminReviewService.AdminReviewRow;
import com.locallife.common.api.PageResult;
import com.locallife.common.support.PageResults;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import com.locallife.review.entity.Review;
import com.locallife.user.support.UserLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 管理端评价行的装配：商家名、商品名、用户昵称按当页评价批量回填。
 * <p>
 * 只做「评价实体 → 展示行」的投影，筛选条件、隐藏/恢复与评分重算仍在
 * {@code AdminReviewService}；目标被删时名称字段为 null，不套展示兜底。
 */
@Component
@RequiredArgsConstructor
public class AdminReviewRowAssembler {

    private final MerchantNameLookup merchantNameLookup;
    private final ProductMapper productMapper;
    private final UserLookup userLookup;

    /** 分页结果按当页评价批量回填名称后再映射成对外分页。 */
    public PageResult<AdminReviewRow> assemble(IPage<Review> page) {
        List<Review> reviews = page.getRecords();
        Map<Long, String> merchantNames =
                merchantNameLookup.lookup(reviews, Review::getMerchantId);
        Map<Long, String> productTitles = productTitles(reviews);
        Map<Long, String> nicknames = userLookup.nicknames(reviews, Review::getUserId);
        return PageResults.map(page,
                row -> toRow(row, merchantNames, productTitles, nicknames));
    }

    /** 单条评价行；隐藏/恢复后返回更新后的行。 */
    public AdminReviewRow assemble(Review review) {
        List<Review> reviews = List.of(review);
        Map<Long, String> merchantNames =
                merchantNameLookup.lookup(reviews, Review::getMerchantId);
        Map<Long, String> productTitles = productTitles(reviews);
        Map<Long, String> nicknames = userLookup.nicknames(reviews, Review::getUserId);
        return toRow(review, merchantNames, productTitles, nicknames);
    }

    private Map<Long, String> productTitles(List<Review> rows) {
        Set<Long> ids = rows.stream()
                .map(Review::getProductId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return productMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(Product::getId, Product::getTitle, (a, b) -> a));
    }

    private static AdminReviewRow toRow(Review review, Map<Long, String> merchantNames,
                                        Map<Long, String> productTitles,
                                        Map<Long, String> nicknames) {
        return new AdminReviewRow(
                review.getId(),
                review.getUserId(),
                nicknames.get(review.getUserId()),
                review.getMerchantId(),
                merchantNames.get(review.getMerchantId()),
                review.getProductId(),
                productTitles.get(review.getProductId()),
                review.getRating(),
                review.getContent(),
                review.getStatus(),
                review.getCreatedAt());
    }
}
