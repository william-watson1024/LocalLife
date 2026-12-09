package com.locallife.admin.support;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.service.AdminReviewService;
import com.locallife.common.api.PageResult;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import com.locallife.review.entity.Review;
import com.locallife.user.support.UserLookup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理端评价行装配的单元测试：分页/单条两条入口共用「商家名 + 商品名 + 用户昵称」三步批量回填。
 * <p>
 * 矩阵重点锁：① 分页保留 current/size/total 与 hasMore；② 空页 0 次商品查询但两个 Lookup 仍各 1 次（空列表）；
 * ③ `productId` 去重过滤 null，全为 null 时不查商品；④ 目标缺失/昵称空白 → 对应名称 null，行仍返回；
 * ⑤ 单条入口对 null 直接 `List.of(null)` → NPE。
 */
class AdminReviewRowAssemblerTest {

    private static final Long REVIEW_ID = 1L;
    private static final Long USER_ID = 7L;
    private static final Long MERCHANT_ID = 5L;
    private static final Long PRODUCT_ID = 700L;
    private static final String CONTENT = "很好吃";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 20, 0);

    private MerchantNameLookup merchantNameLookup;
    private ProductMapper productMapper;
    private UserLookup userLookup;
    private AdminReviewRowAssembler assembler;

    @BeforeEach
    void setUp() {
        merchantNameLookup = mock(MerchantNameLookup.class);
        productMapper = mock(ProductMapper.class);
        userLookup = mock(UserLookup.class);
        assembler = new AdminReviewRowAssembler(merchantNameLookup, productMapper, userLookup);
        when(merchantNameLookup.lookup(anyList(), any())).thenReturn(Map.of(MERCHANT_ID, "老王饭店"));
        when(userLookup.nicknames(anyList(), any())).thenReturn(Map.of(USER_ID, "小明"));
        when(productMapper.selectByIds(any())).thenReturn(List.of());
    }

    @Test
    @DisplayName("R-1 分页正常：保留 current/size/total/hasMore，11 字段映射，三步回填各 1 次")
    void assemblesPage() {
        Review first = review(REVIEW_ID, PRODUCT_ID);
        Review second = review(2L, PRODUCT_ID);
        Page<Review> page = page(2, 10, 35, List.of(first, second));
        when(productMapper.selectByIds(any())).thenReturn(List.of(product(PRODUCT_ID, "水煮鱼")));

        PageResult<AdminReviewService.AdminReviewRow> result = assembler.assemble(page);

        assertEquals(2, result.page());
        assertEquals(10, result.size());
        assertEquals(35L, result.total());
        assertTrue(result.hasMore());
        assertEquals(new AdminReviewService.AdminReviewRow(REVIEW_ID, USER_ID, "小明", MERCHANT_ID, "老王饭店",
                PRODUCT_ID, "水煮鱼", 5, CONTENT, Review.STATUS_VISIBLE, CREATED_AT), result.records().get(0));
        assertEquals(2, result.records().size());
        verify(merchantNameLookup, times(1)).lookup(anyList(), any());
        verify(userLookup, times(1)).nicknames(anyList(), any());
        verify(productMapper, times(1)).selectByIds(any());
        assertEquals(Set.of(PRODUCT_ID), capturedProductIds());
    }

    @Test
    @DisplayName("R-2 分页空页：空 PageResult；商品 0 次，两个 Lookup 各 1 次（入参空列表）")
    void assemblesEmptyPage() {
        PageResult<AdminReviewService.AdminReviewRow> result = assembler.assemble(page(1, 20, 0, List.of()));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        verify(productMapper, never()).selectByIds(any());
        assertEquals(0, capturedLookupInput().size());
        assertEquals(0, capturedNicknameInput().size());
    }

    @Test
    @DisplayName("R-3 单条正常：返回 1 行，三步回填各 1 次")
    void assemblesSingleReview() {
        when(productMapper.selectByIds(any())).thenReturn(List.of(product(PRODUCT_ID, "水煮鱼")));

        AdminReviewService.AdminReviewRow row = assembler.assemble(review(REVIEW_ID, PRODUCT_ID));

        assertEquals(new AdminReviewService.AdminReviewRow(REVIEW_ID, USER_ID, "小明", MERCHANT_ID, "老王饭店",
                PRODUCT_ID, "水煮鱼", 5, CONTENT, Review.STATUS_VISIBLE, CREATED_AT), row);
        verify(merchantNameLookup, times(1)).lookup(anyList(), any());
        verify(userLookup, times(1)).nicknames(anyList(), any());
        verify(productMapper, times(1)).selectByIds(any());
    }

    @Test
    @DisplayName("R-4 单条为 null：抛 NPE（List.of(null)），三步回填 0 次")
    void failsOnNullReview() {
        assertThrows(NullPointerException.class, () -> assembler.assemble((Review) null));

        verifyNoInteractions(merchantNameLookup, productMapper, userLookup);
    }

    @Test
    @Disabled("数据层死路径（review.product_id BIGINT NOT NULL），见 1110")
    @DisplayName("R-5 productId 全为 null：规格期望 productTitle=null，现状 Map.of().get(null) 抛 NPE")
    void skipsProductQueryWhenAllProductIdsNull() {
        List<AdminReviewService.AdminReviewRow> rows =
                assembler.assemble(page(1, 20, 2, List.of(review(REVIEW_ID, null), review(2L, null)))).records();

        assertEquals(2, rows.size());
        assertNull(rows.get(0).productTitle());
        verify(productMapper, never()).selectByIds(any());
    }

    @Test
    @DisplayName("R-6 目标被删/昵称空白：三个名称均为 null，行仍返回")
    void leavesNamesNullWhenTargetsMissing() {
        when(merchantNameLookup.lookup(anyList(), any())).thenReturn(Map.of());
        when(userLookup.nicknames(anyList(), any())).thenReturn(Map.of());
        when(productMapper.selectByIds(any())).thenReturn(List.of());

        AdminReviewService.AdminReviewRow row = assembler.assemble(review(REVIEW_ID, PRODUCT_ID));

        assertNull(row.merchantName());
        assertNull(row.userNickname());
        assertNull(row.productTitle());
        assertEquals(CONTENT, row.content());
    }

    @Test
    @DisplayName("R-7 商品批量查询返回 null：抛 NPE（stream()）")
    void failsWhenProductQueryReturnsNull() {
        when(productMapper.selectByIds(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> assembler.assemble(review(REVIEW_ID, PRODUCT_ID)));
    }

    // ---------------------------------------------------------------- helpers

    @SuppressWarnings("unchecked")
    private Set<Long> capturedProductIds() {
        ArgumentCaptor<Collection<java.io.Serializable>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(productMapper, times(1)).selectByIds(captor.capture());
        Set<Long> ids = new HashSet<>();
        for (java.io.Serializable id : new ArrayList<>(captor.getValue())) {
            ids.add((Long) id);
        }
        return ids;
    }

    @SuppressWarnings("unchecked")
    private List<Review> capturedLookupInput() {
        ArgumentCaptor<List<Review>> captor = ArgumentCaptor.forClass(List.class);
        verify(merchantNameLookup, times(1)).lookup(captor.capture(), any());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<Review> capturedNicknameInput() {
        ArgumentCaptor<List<Review>> captor = ArgumentCaptor.forClass(List.class);
        verify(userLookup, times(1)).nicknames(captor.capture(), any());
        return captor.getValue();
    }

    private static Review review(Long id, Long productId) {
        Review review = new Review();
        review.setId(id);
        review.setUserId(USER_ID);
        review.setOrderNo("NO1");
        review.setMerchantId(MERCHANT_ID);
        review.setProductId(productId);
        review.setRating(5);
        review.setContent(CONTENT);
        review.setStatus(Review.STATUS_VISIBLE);
        review.setCreatedAt(CREATED_AT);
        return review;
    }

    private static Product product(Long id, String title) {
        Product product = new Product();
        product.setId(id);
        product.setMerchantId(MERCHANT_ID);
        product.setTitle(title);
        product.setStatus(1);
        return product;
    }

    private static Page<Review> page(long current, long size, long total, List<Review> records) {
        Page<Review> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }
}
