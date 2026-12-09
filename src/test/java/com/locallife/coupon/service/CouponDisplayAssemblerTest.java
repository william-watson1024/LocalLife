package com.locallife.coupon.service;

import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 券列表展示字段回填的单元测试：券中心补商家名、我的券补券名与商家名（就地 set，不返回新对象）。
 * <p>
 * 类是**包级**且两个方法也是包级 void，所以测试必须同包并直接断言入参对象被改后的字段。
 * 矩阵重点锁：① id 去重且先过滤 null，空集合直接 return（0 次查询）；② 商家缺键 → null；
 * ③ 模板不存在时**不覆盖**调用方已有的 title；④ 券的 merchantId 为 null 时不查也不 set（保留原值）。
 */
class CouponDisplayAssemblerTest {

    private static final Long MERCHANT_ID = 5L;
    private static final Long OTHER_MERCHANT_ID = 8L;
    private static final Long TEMPLATE_ID = 7L;
    private static final Long OTHER_TEMPLATE_ID = 8L;

    private CouponTemplateMapper templateMapper;
    private MerchantDirectory merchantDirectory;
    private CouponDisplayAssembler assembler;

    @BeforeEach
    void setUp() {
        templateMapper = mock(CouponTemplateMapper.class);
        merchantDirectory = mock(MerchantDirectory.class);
        assembler = new CouponDisplayAssembler(templateMapper, merchantDirectory);
    }

    @Test
    @DisplayName("C-1 券中心回填：两个商家的模板分别回填名字，findAll 1 次（ids 去重）")
    void fillsMerchantNamesForCatalog() {
        CouponTemplate first = template(TEMPLATE_ID, MERCHANT_ID);
        CouponTemplate second = template(OTHER_TEMPLATE_ID, OTHER_MERCHANT_ID);
        when(merchantDirectory.findAll(any())).thenReturn(Map.of(
                MERCHANT_ID, snapshot(MERCHANT_ID, "老王"),
                OTHER_MERCHANT_ID, snapshot(OTHER_MERCHANT_ID, "小李")));

        assembler.fillMerchantNames(List.of(first, second));

        assertEquals("老王", first.getMerchantName());
        assertEquals("小李", second.getMerchantName());
        verify(merchantDirectory, times(1)).findAll(any());
        assertEquals(Set.of(MERCHANT_ID, OTHER_MERCHANT_ID), capturedMerchantIds());
    }

    @Test
    @DisplayName("C-2 无商家 id：null 与空列表都不查商家，字段保持 null")
    void skipsLookupWithoutMerchantIds() {
        CouponTemplate withoutMerchant = template(TEMPLATE_ID, null);

        assembler.fillMerchantNames(List.of(withoutMerchant));
        assembler.fillMerchantNames(List.of());

        assertNull(withoutMerchant.getMerchantName());
        verifyNoInteractions(merchantDirectory);
    }

    @Test
    @DisplayName("C-3 商家缺失：findAll 返回空 Map → merchantName=null，不抛异常")
    void leavesMerchantNameNullWhenMissing() {
        CouponTemplate template = template(TEMPLATE_ID, MERCHANT_ID);
        when(merchantDirectory.findAll(any())).thenReturn(Map.of());

        assembler.fillMerchantNames(List.of(template));

        assertNull(template.getMerchantName());
    }

    @Test
    @DisplayName("C-4 我的券回填：title 与 merchantName 都回填，两个批量各 1 次")
    void fillsUserCoupons() {
        UserCoupon first = userCoupon(1L, TEMPLATE_ID, MERCHANT_ID);
        UserCoupon second = userCoupon(2L, OTHER_TEMPLATE_ID, OTHER_MERCHANT_ID);
        when(templateMapper.selectByIds(any())).thenReturn(List.of(
                template(TEMPLATE_ID, MERCHANT_ID, "满100减10"),
                template(OTHER_TEMPLATE_ID, OTHER_MERCHANT_ID, "满50减5")));
        when(merchantDirectory.findAll(any())).thenReturn(Map.of(
                MERCHANT_ID, snapshot(MERCHANT_ID, "老王"),
                OTHER_MERCHANT_ID, snapshot(OTHER_MERCHANT_ID, "小李")));

        assembler.fillUserCoupons(List.of(first, second));

        assertEquals("满100减10", first.getTitle());
        assertEquals("老王", first.getMerchantName());
        assertEquals("满50减5", second.getTitle());
        assertEquals("小李", second.getMerchantName());
        verify(templateMapper, times(1)).selectByIds(any());
        verify(merchantDirectory, times(1)).findAll(any());
        assertEquals(Set.of(TEMPLATE_ID, OTHER_TEMPLATE_ID), capturedTemplateIds());
        assertEquals(Set.of(MERCHANT_ID, OTHER_MERCHANT_ID), capturedMerchantIds());
    }

    @Test
    @DisplayName("C-5 我的券空列表：直接返回，模板与商家都 0 次")
    void skipsUserCouponFillForEmptyList() {
        assembler.fillUserCoupons(List.of());

        verifyNoInteractions(templateMapper, merchantDirectory);
    }

    @Test
    @DisplayName("C-6 模板缺失 + merchantId 为 null：保留调用方原值，不覆盖、不抛异常")
    void keepsOriginalValuesWhenLookupsMiss() {
        UserCoupon coupon = userCoupon(1L, 99L, null);
        coupon.setTitle("原券名");
        coupon.setMerchantName("原商家");
        when(templateMapper.selectByIds(any())).thenReturn(List.of());

        assembler.fillUserCoupons(List.of(coupon));

        assertEquals("原券名", coupon.getTitle(), "模板不存在时不应覆盖 title");
        assertEquals("原商家", coupon.getMerchantName(), "merchantId 为 null 时不查也不 set");
        assertEquals(Set.of(99L), capturedTemplateIds());
        verify(merchantDirectory, never()).findAll(any());
    }

    // ---------------------------------------------------------------- helpers

    @SuppressWarnings("unchecked")
    private Set<Long> capturedMerchantIds() {
        ArgumentCaptor<Collection<Long>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(merchantDirectory, times(1)).findAll(captor.capture());
        return new HashSet<>(captor.getValue());
    }

    @SuppressWarnings("unchecked")
    private Set<Long> capturedTemplateIds() {
        ArgumentCaptor<Collection<Serializable>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(templateMapper, times(1)).selectByIds(captor.capture());
        return toIdSet(captor.getValue());
    }

    private static Set<Long> toIdSet(Collection<Serializable> captured) {
        Set<Long> ids = new HashSet<>();
        for (Serializable id : new ArrayList<>(captured)) {
            ids.add((Long) id);
        }
        return ids;
    }

    private static MerchantDirectory.MerchantSnapshot snapshot(Long id, String name) {
        return new MerchantDirectory.MerchantSnapshot(id, name, "中山路1号", "13800000000", "10:00-22:00", 1, 1);
    }

    private static CouponTemplate template(Long id, Long merchantId) {
        return template(id, merchantId, "券");
    }

    private static CouponTemplate template(Long id, Long merchantId, String title) {
        CouponTemplate template = new CouponTemplate();
        template.setId(id);
        template.setMerchantId(merchantId);
        template.setTitle(title);
        template.setThresholdAmount(new BigDecimal("100.00"));
        template.setDiscountAmount(new BigDecimal("10.00"));
        template.setStatus(1);
        return template;
    }

    private static UserCoupon userCoupon(Long id, Long templateId, Long merchantId) {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(id);
        coupon.setUserId(9L);
        coupon.setTemplateId(templateId);
        coupon.setMerchantId(merchantId);
        coupon.setStatus(0);
        return coupon;
    }
}
