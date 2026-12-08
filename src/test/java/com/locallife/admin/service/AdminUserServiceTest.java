package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import com.locallife.favorite.mapper.UserFavoriteMapper;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import com.locallife.review.entity.Review;
import com.locallife.review.mapper.ReviewMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 后台用户管理服务的单元测试：用户分页（手机号脱敏、三条件校验顺序）、详情（4 个统计 + 最近 5 单 +
 * 商家名回填）、启用/禁用（管理员保护、自禁用保护、0 行回读三类结果）。
 * <p>
 * 本类此前零覆盖，矩阵按「先校验后查库」「UPDATE 带 is_admin=0 乐观条件」「影响 0 行时靠二次回读区分
 * 同值/被提权/被删除」逐条锁定；列表与详情对手机号的处理不同（脱敏 vs 完整）也在 M 组单独锁死。
 */
class AdminUserServiceTest {

    private static final Long USER_ID = 1L;
    private static final Long MERCHANT_ID = 5L;
    private static final Long OTHER_MERCHANT_ID = 6L;
    private static final String PHONE = "13800001234";
    private static final String NICKNAME = "小明";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final BigDecimal PAY_AMOUNT = new BigDecimal("100.00");
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 8, 9, 0);

    private UserMapper userMapper;
    private MerchantOrderMapper merchantOrderMapper;
    private ReviewMapper reviewMapper;
    private UserFavoriteMapper userFavoriteMapper;
    private MerchantNameLookup merchantNameLookup;
    private AdminUserService service;

    /**
     * list/updateStatus 构造 &lt;User&gt; 的 Wrapper，detail 还会构造 MerchantOrder/Review/UserFavorite 的
     * Wrapper，4 个实体的表元数据都必须先注册。
     */
    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, User.class);
        TableInfoHelper.initTableInfo(assistant, MerchantOrder.class);
        TableInfoHelper.initTableInfo(assistant, Review.class);
        TableInfoHelper.initTableInfo(assistant, UserFavorite.class);
    }

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        merchantOrderMapper = mock(MerchantOrderMapper.class);
        reviewMapper = mock(ReviewMapper.class);
        userFavoriteMapper = mock(UserFavoriteMapper.class);
        merchantNameLookup = mock(MerchantNameLookup.class);
        service = new AdminUserService(userMapper, merchantOrderMapper, reviewMapper, userFavoriteMapper,
                merchantNameLookup);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("L-1 正常分页：只 select 6 列（无 password_hash）、脱敏手机号、id 倒序")
    void listReturnsMaskedUserRows() {
        User first = user(USER_ID, PHONE, 0, 0);
        User second = user(2L, "13900005678", 1, 1);
        when(userMapper.selectPage(any(), any())).thenReturn(page(1, 20, 2, List.of(first, second)));

        PageResult<AdminUserService.AdminUserRow> result = service.list(null, null, null, pageQuery("1", "20"));

        assertEquals(2L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertFalse(result.hasMore());
        assertEquals(List.of(
                new AdminUserService.AdminUserRow(USER_ID, "138****1234", NICKNAME, 0, false, CREATED_AT),
                new AdminUserService.AdminUserRow(2L, "139****5678", NICKNAME, 1, true, CREATED_AT)),
                result.records());

        AbstractWrapper<User, ?, ?> wrapper = captureListWrapper();
        String select = wrapper.getSqlSelect();
        List<String> columns = Arrays.stream(select.split(",")).map(String::trim).toList();
        assertEquals(List.of("id", "phone", "nickname", "status", "is_admin", "created_at"), columns,
                () -> "列表只允许查这 6 列（不能带 password_hash）：" + select);
        assertFalse(select.contains("password_hash"), () -> "不得查询 password_hash：" + select);
        String where = wrapper.getSqlSegment();
        assertFalse(hasCondition(where, "status"), () -> "无 status 筛选：" + where);
        assertFalse(hasCondition(where, "is_admin"), () -> "无 admin 筛选：" + where);
        assertFalse(where.toUpperCase().contains("LIKE"), () -> "无关键词不应有 LIKE：" + where);
        assertEquals(List.of("ID DESC"), orderByColumns(where));
        assertTrue(paramsOf(wrapper).isEmpty(), () -> "无筛选时不应有绑定参数：" + paramsOf(wrapper));
    }

    @Test
    @DisplayName("L-2 status 过滤：wrapper 含 status = ? 绑定 1")
    void listFiltersByStatus() {
        when(userMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(user(USER_ID, PHONE, 1, 0))));

        PageResult<AdminUserService.AdminUserRow> result = service.list(null, 1, null, pageQuery("1", "20"));

        assertEquals(Integer.valueOf(1), result.records().get(0).status());
        AbstractWrapper<User, ?, ?> wrapper = captureListWrapper();
        assertTrue(hasCondition(wrapper.getSqlSegment(), "status"));
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size(), () -> "只绑定 status：" + params);
        assertTrue(params.containsValue(1));
    }

    @Test
    @DisplayName("L-3 admin 过滤：wrapper 含 is_admin = ? 绑定 1")
    void listFiltersByAdminFlag() {
        when(userMapper.selectPage(any(), any())).thenReturn(page(1, 20, 1, List.of(user(USER_ID, PHONE, 0, 1))));

        PageResult<AdminUserService.AdminUserRow> result = service.list(null, null, 1, pageQuery("1", "20"));

        assertTrue(result.records().get(0).isAdmin());
        AbstractWrapper<User, ?, ?> wrapper = captureListWrapper();
        assertTrue(hasCondition(wrapper.getSqlSegment(), "is_admin"));
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(1, params.size());
        assertTrue(params.containsValue(1));
    }

    @Test
    @DisplayName("L-4 关键词 trim + OR：手机号/昵称两列同一括号内 OR，参数均为 %13800%")
    void listFiltersByTrimmedKeyword() {
        when(userMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(" 13800 ", null, null, pageQuery("1", "20"));

        AbstractWrapper<User, ?, ?> wrapper = captureListWrapper();
        String where = wrapper.getSqlSegment();
        String compact = where.replaceAll("\\s+", "").toUpperCase();
        assertTrue(hasLike(where, "phone"), () -> "应含 phone LIKE：" + where);
        assertTrue(hasLike(where, "nickname"), () -> "应含 nickname LIKE：" + where);
        assertTrue(compact.contains("(PHONELIKE") && compact.contains("ORNICKNAMELIKE"),
                () -> "两个 LIKE 必须在同一括号内 OR：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "两个 LIKE 各绑一个 %13800%：" + params);
        assertEquals(2, params.values().stream().filter("%13800%"::equals).count());
        assertFalse(params.containsValue(" 13800 "), "不得把未 trim 的关键词下发");
    }

    @ParameterizedTest(name = "keyword={0}")
    @MethodSource("blankKeywords")
    @DisplayName("L-5 关键词 null/空白：不加 like 条件，仍只查一次")
    void listSkipsBlankKeyword(String keyword) {
        when(userMapper.selectPage(any(), any())).thenReturn(page(1, 20, 0, List.of()));

        service.list(keyword, null, null, pageQuery("1", "20"));

        AbstractWrapper<User, ?, ?> wrapper = captureListWrapper();
        assertFalse(wrapper.getSqlSegment().toUpperCase().contains("LIKE"),
                () -> "空白关键词不应加 LIKE：" + wrapper.getSqlSegment());
        assertTrue(paramsOf(wrapper).isEmpty());
    }

    @Test
    @DisplayName("L-6 关键词超长：PARAM_ERROR「搜索关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "搜索关键词过长",
                () -> service.list("k".repeat(65), null, null, pageQuery("1", "20")));

        verifyNoInteractions(userMapper);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("L-7 非法 status：PARAM_ERROR「状态不正确」，不查库")
    void listRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.list(null, status, null, pageQuery("1", "20")));

        verifyNoInteractions(userMapper);
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("invalidAdminOrOrderCases")
    @DisplayName("L-8 非法 admin 与校验顺序：admin 非法报「管理员标记不正确」；status 非法优先")
    void listValidatesAdminFlagAndOrder(String keyword, Integer status, Integer admin, String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.list(keyword, status, admin, pageQuery("1", "20")));

        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("L-9 空页与分页钳制：records=[]、total=0、传出 Page 为 1/100")
    void listClampsPagingAndReturnsEmptyPage() {
        when(userMapper.selectPage(any(), any())).thenReturn(page(1, 100, 0, List.of()));

        PageResult<AdminUserService.AdminUserRow> result = service.list(null, null, null, pageQuery("0", "1000"));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertEquals(1, result.page());
        assertEquals(100, result.size());
        assertFalse(result.hasMore());
        ArgumentCaptor<Page> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(userMapper, times(1)).selectPage(pageCaptor.capture(), any());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
    }

    // ----------------------------------------------------------------- detail

    @Test
    @DisplayName("D-1 正常详情：4 个统计 + 最近订单（商家名回填）+ 完整手机号")
    void detailReturnsCountsAndRecentOrders() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0));
        when(merchantOrderMapper.selectCount(any())).thenReturn(10L, 3L);
        when(reviewMapper.selectCount(any())).thenReturn(7L);
        when(userFavoriteMapper.selectCount(any())).thenReturn(5L);
        MerchantOrder order1 = merchantOrder("NO1", MERCHANT_ID, "双人套餐", PAY_AMOUNT, 60, PAID_AT);
        MerchantOrder order2 = merchantOrder("NO2", OTHER_MERCHANT_ID, "单人套餐", new BigDecimal("50.00"), 20,
                PAID_AT.minusHours(1));
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(order1, order2));
        when(merchantNameLookup.lookup(any(), any()))
                .thenReturn(Map.of(MERCHANT_ID, "老王饭店", OTHER_MERCHANT_ID, "小李面馆"));

        AdminUserService.AdminUserDetail detail = service.detail(USER_ID);

        assertEquals(new AdminUserService.AdminUserDetail(USER_ID, PHONE, NICKNAME, 0, false, CREATED_AT,
                10L, 3L, 7L, 5L, List.of(
                new AdminUserService.RecentOrderRow("NO1", "老王饭店", "双人套餐", PAY_AMOUNT, 60, PAID_AT),
                new AdminUserService.RecentOrderRow("NO2", "小李面馆", "单人套餐", new BigDecimal("50.00"), 20,
                        PAID_AT.minusHours(1)))), detail);
        verify(merchantOrderMapper, times(2)).selectCount(any());
        verify(reviewMapper, times(1)).selectCount(any());
        verify(userFavoriteMapper, times(1)).selectCount(any());
        verify(merchantOrderMapper, times(1)).selectList(any());
        verify(merchantNameLookup, times(1)).lookup(any(), any());
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("missingUsers")
    @DisplayName("D-2 用户不存在：NOT_FOUND「用户不存在」；id=null 时不查任何库")
    void detailRejectsMissingUser(Long id, boolean queried) {
        if (queried) {
            when(userMapper.selectById(id)).thenReturn(null);
        }

        assertBizError(ResultCode.NOT_FOUND, "用户不存在", () -> service.detail(id));

        if (queried) {
            verify(userMapper, times(1)).selectById(id);
        } else {
            verifyNoInteractions(userMapper);
        }
        verifyNoInteractions(merchantOrderMapper, reviewMapper, userFavoriteMapper, merchantNameLookup);
    }

    @Test
    @DisplayName("D-3 统计为 null：四个计数都按 0 计，不 NPE")
    void detailTreatsNullCountsAsZero() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0));
        when(merchantOrderMapper.selectCount(any())).thenReturn(null);
        when(reviewMapper.selectCount(any())).thenReturn(null);
        when(userFavoriteMapper.selectCount(any())).thenReturn(null);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(any(), any())).thenReturn(Map.of());

        AdminUserService.AdminUserDetail detail = service.detail(USER_ID);

        assertEquals(0L, detail.paidOrderCount());
        assertEquals(0L, detail.refundOrderCount());
        assertEquals(0L, detail.reviewCount());
        assertEquals(0L, detail.favoriteCount());
        assertTrue(detail.recentOrders().isEmpty());
    }

    @Test
    @DisplayName("D-4 退款数口径：第 2 次订单统计带 refund_status IS NOT NULL")
    void detailCountsRefundsWithNotNullFilter() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0));
        when(merchantOrderMapper.selectCount(any())).thenReturn(10L, 3L);
        when(reviewMapper.selectCount(any())).thenReturn(7L);
        when(userFavoriteMapper.selectCount(any())).thenReturn(5L);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(any(), any())).thenReturn(Map.of());

        AdminUserService.AdminUserDetail detail = service.detail(USER_ID);

        ArgumentCaptor<Wrapper<MerchantOrder>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantOrderMapper, times(2)).selectCount(wrapperCaptor.capture());
        List<Wrapper<MerchantOrder>> wrappers = wrapperCaptor.getAllValues();
        AbstractWrapper<MerchantOrder, ?, ?> allOrders = orderDetailOf(wrappers.get(0));
        AbstractWrapper<MerchantOrder, ?, ?> refunds = orderDetailOf(wrappers.get(1));
        assertTrue(hasCondition(allOrders.getSqlSegment(), "user_id"));
        assertFalse(hasIsNotNull(allOrders.getSqlSegment(), "refund_status"),
                () -> "已支付口径不带 refund_status 条件：" + allOrders.getSqlSegment());
        assertTrue(hasCondition(refunds.getSqlSegment(), "user_id"));
        assertTrue(hasIsNotNull(refunds.getSqlSegment(), "refund_status"),
                () -> "退款口径必须 refund_status IS NOT NULL：" + refunds.getSqlSegment());
        assertTrue(paramsOf(allOrders).containsValue(USER_ID));
        assertTrue(paramsOf(refunds).containsValue(USER_ID));
        assertEquals(3L, detail.refundOrderCount());
    }

    @Test
    @DisplayName("D-5 最近订单为空：recentOrders=[]，lookup 仍以空集合调用 1 次")
    void detailHandlesEmptyRecentOrders() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0));
        when(merchantOrderMapper.selectCount(any())).thenReturn(0L);
        when(reviewMapper.selectCount(any())).thenReturn(0L);
        when(userFavoriteMapper.selectCount(any())).thenReturn(0L);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(any(), any())).thenReturn(Map.of());

        AdminUserService.AdminUserDetail detail = service.detail(USER_ID);

        assertTrue(detail.recentOrders().isEmpty());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Collection<MerchantOrder>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        verify(merchantNameLookup, times(1)).lookup(rowsCaptor.capture(), any());
        assertTrue(rowsCaptor.getValue().isEmpty(), "空列表也要调用一次 lookup");
    }

    @Test
    @DisplayName("D-6 商家被删：lookup 缺失该键时 merchantName 为 null，其余字段照常")
    void detailLeavesMerchantNameNullWhenMissing() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0));
        when(merchantOrderMapper.selectCount(any())).thenReturn(10L, 3L);
        when(reviewMapper.selectCount(any())).thenReturn(7L);
        when(userFavoriteMapper.selectCount(any())).thenReturn(5L);
        when(merchantOrderMapper.selectList(any()))
                .thenReturn(List.of(merchantOrder("NO1", MERCHANT_ID, "双人套餐", PAY_AMOUNT, 60, PAID_AT)));
        when(merchantNameLookup.lookup(any(), any())).thenReturn(Map.of());

        AdminUserService.AdminUserDetail detail = service.detail(USER_ID);

        assertEquals(1, detail.recentOrders().size());
        assertNull(detail.recentOrders().get(0).merchantName());
        assertEquals("NO1", detail.recentOrders().get(0).orderNo());
        assertEquals(PAY_AMOUNT, detail.recentOrders().get(0).payAmount());
    }

    @Test
    @DisplayName("D-7 管理员用户详情：正常返回 isAdmin=true，不返回 403")
    void detailAllowsAdminUser() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 1));
        when(merchantOrderMapper.selectCount(any())).thenReturn(1L);
        when(reviewMapper.selectCount(any())).thenReturn(0L);
        when(userFavoriteMapper.selectCount(any())).thenReturn(0L);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(any(), any())).thenReturn(Map.of());

        AdminUserService.AdminUserDetail detail = service.detail(USER_ID);

        assertTrue(detail.isAdmin());
        assertEquals(PHONE, detail.phone());
    }

    @Test
    @DisplayName("D-8 两次订单查询条件一致：user_id=? + paid_at/order_no 倒序 + LIMIT 5")
    void detailUsesConsistentOrderConditions() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0));
        when(merchantOrderMapper.selectCount(any())).thenReturn(10L, 3L);
        when(reviewMapper.selectCount(any())).thenReturn(7L);
        when(userFavoriteMapper.selectCount(any())).thenReturn(5L);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(any(), any())).thenReturn(Map.of());

        service.detail(USER_ID);

        ArgumentCaptor<Wrapper<MerchantOrder>> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantOrderMapper, times(2)).selectCount(countCaptor.capture());
        for (Wrapper<MerchantOrder> wrapper : countCaptor.getAllValues()) {
            AbstractWrapper<MerchantOrder, ?, ?> detailWrapper = orderDetailOf(wrapper);
            assertTrue(hasCondition(detailWrapper.getSqlSegment(), "user_id"),
                    () -> "统计必须按 user_id：" + detailWrapper.getSqlSegment());
            assertTrue(paramsOf(detailWrapper).containsValue(USER_ID));
        }
        ArgumentCaptor<Wrapper<MerchantOrder>> listCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantOrderMapper, times(1)).selectList(listCaptor.capture());
        AbstractWrapper<MerchantOrder, ?, ?> listWrapper = orderDetailOf(listCaptor.getValue());
        String where = listWrapper.getSqlSegment();
        assertTrue(hasCondition(where, "user_id"), () -> "最近订单必须按 user_id：" + where);
        assertEquals(List.of("PAID_AT DESC", "ORDER_NO DESC"), orderByColumns(where));
        assertTrue(where.toUpperCase().contains("LIMIT 5"), () -> "最近订单只取 5 条：" + where);
    }

    // ----------------------------------------------------------- updateStatus

    @Test
    @DisplayName("U-1 禁用普通用户：patch 实体只带 status=1，WHERE id + is_admin=0，回读 2 次")
    void updateStatusDisablesUser() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0), user(USER_ID, PHONE, 1, 0));
        when(userMapper.update(any(), any())).thenReturn(1);

        AdminUserService.AdminUserRow row = service.updateStatus(null, USER_ID, 1);

        assertEquals(new AdminUserService.AdminUserRow(USER_ID, "138****1234", NICKNAME, 1, false, CREATED_AT), row);
        assertStatusPatch(captureStatusPatch(), 1);
        AbstractWrapper<User, ?, ?> wrapper = captureStatusWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasCondition(where, "id"), () -> "WHERE 应含 id：" + where);
        assertTrue(hasCondition(where, "is_admin"), () -> "WHERE 应含 is_admin：" + where);
        Map<String, Object> params = paramsOf(wrapper);
        assertEquals(2, params.size(), () -> "只应绑定 id 与 is_admin：" + params);
        assertTrue(params.containsValue(USER_ID), () -> "id 应绑定 1：" + params);
        assertTrue(params.containsValue(0), () -> "is_admin 应绑定 0：" + params);
        verify(userMapper, times(2)).selectById(USER_ID);
    }

    @Test
    @DisplayName("U-2 启用普通用户：patch 实体只带 status=0")
    void updateStatusEnablesUser() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 1, 0), user(USER_ID, PHONE, 0, 0));
        when(userMapper.update(any(), any())).thenReturn(1);

        AdminUserService.AdminUserRow row = service.updateStatus(null, USER_ID, 0);

        assertEquals(Integer.valueOf(0), row.status());
        assertStatusPatch(captureStatusPatch(), 0);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {0, 1})
    @DisplayName("U-3 目标是管理员：FORBIDDEN「管理员账号不能在这里禁用」（启用同样拒绝），不写库")
    void updateStatusRejectsAdminTarget(int status) {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 1, 1));

        assertBizError(ResultCode.FORBIDDEN, "管理员账号不能在这里禁用",
                () -> service.updateStatus(null, USER_ID, status));

        verify(userMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("U-4 操作自己：FORBIDDEN「不能禁用自己」，不写库（HTTP 不可达，直接调服务）")
    void updateStatusRejectsSelfOperation() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0));

        assertBizError(ResultCode.FORBIDDEN, "不能禁用自己", () -> service.updateStatus(USER_ID, USER_ID, 1));

        verify(userMapper, never()).update(any(), any());
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("missingUpdateTargets")
    @DisplayName("U-5 目标不存在：NOT_FOUND「用户不存在」，不写库")
    void updateStatusRejectsMissingUser(Long id, boolean queried) {
        if (queried) {
            when(userMapper.selectById(id)).thenReturn(null);
        }

        assertBizError(ResultCode.NOT_FOUND, "用户不存在", () -> service.updateStatus(null, id, 1));

        verify(userMapper, never()).update(any(), any());
        if (!queried) {
            verifyNoInteractions(userMapper);
        }
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(ints = {2, -1})
    @DisplayName("U-6 非法状态：PARAM_ERROR「状态不正确」，先校验后查库")
    void updateStatusRejectsInvalidStatus(int status) {
        assertBizError(ResultCode.PARAM_ERROR, "状态不正确",
                () -> service.updateStatus(null, USER_ID, status));

        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("U-7 影响 0 行但仍是普通用户：同值更新不算失败，返回当前行")
    void updateStatusToleratesZeroRowsForSameValue() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 1, 0), user(USER_ID, PHONE, 1, 0));
        when(userMapper.update(any(), any())).thenReturn(0);

        AdminUserService.AdminUserRow row = service.updateStatus(null, USER_ID, 1);

        assertEquals(Integer.valueOf(1), row.status());
        assertFalse(row.isAdmin());
        verify(userMapper, times(1)).update(any(), any());
        verify(userMapper, times(2)).selectById(USER_ID);
    }

    @Test
    @DisplayName("U-8 影响 0 行且被并发提权：FORBIDDEN 同一文案，update 已 1 次")
    void updateStatusRejectsPromotedDuringUpdate() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0), user(USER_ID, PHONE, 0, 1));
        when(userMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.FORBIDDEN, "管理员账号不能在这里禁用",
                () -> service.updateStatus(null, USER_ID, 1));

        verify(userMapper, times(1)).update(any(), any());
    }

    @Test
    @DisplayName("U-9 影响 0 行且被并发删除：NOT_FOUND「用户不存在」，update 已 1 次")
    void updateStatusRejectsDeletedDuringUpdate() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, PHONE, 0, 0)).thenReturn(null);
        when(userMapper.update(any(), any())).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "用户不存在",
                () -> service.updateStatus(null, USER_ID, 1));

        verify(userMapper, times(1)).update(any(), any());
    }

    // --------------------------------------------------------------- 脱敏

    @ParameterizedTest(name = "phone={0}")
    @MethodSource("degeneratePhones")
    @DisplayName("M-1 脱敏退化：null/4 位/6 位统一 \"***\"，详情仍返回原值")
    void maskDegradesToStars(String phone) {
        when(userMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 1, List.of(user(USER_ID, phone, 0, 0))));

        AdminUserService.AdminUserRow row = service.list(null, null, null, pageQuery("1", "20")).records().get(0);

        assertEquals("***", row.phoneMasked(), "不足 7 位或没有手机号时统一兜底");

        when(userMapper.selectById(USER_ID)).thenReturn(user(USER_ID, phone, 0, 0));
        when(merchantOrderMapper.selectCount(any())).thenReturn(0L);
        when(reviewMapper.selectCount(any())).thenReturn(0L);
        when(userFavoriteMapper.selectCount(any())).thenReturn(0L);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(any(), any())).thenReturn(Map.of());

        assertEquals(phone, service.detail(USER_ID).phone(), "详情必须返回完整手机号");
    }

    @ParameterizedTest(name = "phone={0}")
    @MethodSource("maskablePhones")
    @DisplayName("M-2 脱敏正常与 7 位：前 3 + **** + 后 4")
    void maskKeepsHeadAndTail(String phone, String expected) {
        when(userMapper.selectPage(any(), any()))
                .thenReturn(page(1, 20, 1, List.of(user(USER_ID, phone, 0, 0))));

        AdminUserService.AdminUserRow row = service.list(null, null, null, pageQuery("1", "20")).records().get(0);

        assertEquals(expected, row.phoneMasked());
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private AbstractWrapper<User, ?, ?> captureListWrapper() {
        ArgumentCaptor<Wrapper<User>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    private AbstractWrapper<User, ?, ?> captureStatusWrapper() {
        ArgumentCaptor<Wrapper<User>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper, times(1)).update(any(), wrapperCaptor.capture());
        return detailOf(wrapperCaptor.getValue());
    }

    /**
     * 启停走「实体 patch + 条件 wrapper」：status 写在实体上，id 只在 WHERE 里。
     */
    private User captureStatusPatch() {
        ArgumentCaptor<User> entityCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper, times(1)).update(entityCaptor.capture(), any());
        return entityCaptor.getValue();
    }

    private static void assertStatusPatch(User patch, int expectedStatus) {
        assertEquals(Integer.valueOf(expectedStatus), patch.getStatus(), "patch 只应带目标状态");
        assertNull(patch.getId(), "id 只能出现在 WHERE");
        assertNull(patch.getPhone());
        assertNull(patch.getNickname());
        assertNull(patch.getIsAdmin());
        assertNull(patch.getPasswordHash());
    }

    private static AbstractWrapper<User, ?, ?> detailOf(Wrapper<User> wrapper) {
        return (AbstractWrapper<User, ?, ?>) wrapper;
    }

    private static AbstractWrapper<MerchantOrder, ?, ?> orderDetailOf(Wrapper<MerchantOrder> wrapper) {
        return (AbstractWrapper<MerchantOrder, ?, ?>) wrapper;
    }

    /**
     * 取 Wrapper 的绑定参数。MP 的条件参数（eq/like/isNotNull）在生成 SQL 片段时才写入，
     * 先触发生成再读。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<?, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    private static boolean hasCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static boolean hasIsNotNull(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+IS\\s+NOT\\s+NULL",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static boolean hasLike(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+LIKE\\s+(?:\\?|#\\{)",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, () -> "查询必须带 ORDER BY：" + where);
        String orderByPart = where.substring(orderByIndex + "ORDER BY".length())
                .replaceAll("(?i)\\s+LIMIT\\s+\\d+\\s*$", "");
        return Arrays.stream(orderByPart.split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private static User user(long id, String phone, Integer status, Integer isAdmin) {
        User user = new User();
        user.setId(id);
        user.setPhone(phone);
        user.setNickname(NICKNAME);
        user.setPasswordHash("H");
        user.setStatus(status);
        user.setIsAdmin(isAdmin);
        user.setCreatedAt(CREATED_AT);
        return user;
    }

    private static MerchantOrder merchantOrder(String orderNo, Long merchantId, String productTitle,
                                               BigDecimal payAmount, Integer orderStatus, LocalDateTime paidAt) {
        MerchantOrder order = new MerchantOrder();
        order.setOrderNo(orderNo);
        order.setMerchantId(merchantId);
        order.setUserId(USER_ID);
        order.setProductTitle(productTitle);
        order.setQuantity(1);
        order.setPayAmount(payAmount);
        order.setOrderStatus(orderStatus);
        order.setPaidAt(paidAt);
        order.setCreatedAt(CREATED_AT);
        return order;
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<User> page(long current, long size, long total, List<User> records) {
        Page<User> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }

    private static Stream<Arguments> blankKeywords() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("   "));
    }

    private static Stream<Arguments> invalidAdminOrOrderCases() {
        return Stream.of(
                Arguments.of(null, 0, 2, "管理员标记不正确"),
                Arguments.of("k".repeat(65), 2, 2, "状态不正确"));
    }

    private static Stream<Arguments> missingUsers() {
        return Stream.of(
                Arguments.of((Long) null, false),
                Arguments.of(USER_ID, true));
    }

    private static Stream<Arguments> missingUpdateTargets() {
        return Stream.of(
                Arguments.of((Long) null, false),
                Arguments.of(USER_ID, true));
    }

    private static Stream<Arguments> degeneratePhones() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("1380"),
                Arguments.of("123456"));
    }

    private static Stream<Arguments> maskablePhones() {
        return Stream.of(
                Arguments.of(PHONE, "138****1234"),
                Arguments.of("1234567", "123****4567"));
    }
}
