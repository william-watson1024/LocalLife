package com.locallife.coupon.task;

import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import com.locallife.coupon.mapper.UserCouponMapper;
import com.locallife.coupon.task.mapper.CouponTaskBatchMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
 * V2 受众查询服务的单元测试：同 root 已发集合（首次跳过查询）、用户快照、每人在本券下的已领数、限领数。
 * <p>
 * 本类此前零覆盖，且没有 public 方法（全部包级可见，同包测试直接调）。矩阵重点锁：① `isFirstPass` 三条件
 * （root 本身 + 未预扣 + PENDING/null）与「首次仍回写 existingCount=0」；② `reservedCount≠0` 时永不覆盖；
 * ③ `templateIssuedBefore==0` → 不可变 `Map.of()` 且不查已领；④ `limitOf` 把 null/0/负统一兜成 1。
 */
class CouponTaskV2AudienceServiceTest {

    private static final Long ROOT_TASK_ID = 1L;
    private static final Long SUB_TASK_PARENT_ID = 100L;
    private static final Long TEMPLATE_ID = 7L;
    private static final List<Long> USER_IDS = List.of(11L, 12L);

    private CouponTaskBatchMapper batchMapper;
    private UserCouponMapper userCouponMapper;
    private UserMapper userMapper;
    private CouponTemplateMapper templateMapper;
    private CouponTaskV2AudienceService service;

    @BeforeEach
    void setUp() {
        batchMapper = mock(CouponTaskBatchMapper.class);
        userCouponMapper = mock(UserCouponMapper.class);
        userMapper = mock(UserMapper.class);
        templateMapper = mock(CouponTemplateMapper.class);
        service = new CouponTaskV2AudienceService(batchMapper, userCouponMapper, userMapper, templateMapper);
    }

    // ------------------------------------------------------------ loadExisting

    @Test
    @DisplayName("E-1 首次处理（reserved/status 全 null）：不查已发，仍回写 existingCount=0")
    void loadExistingSkipsQueryOnFirstPass() {
        CouponTask task = task(null, 0);
        CouponTaskBatch batch = batch(null, null);

        Set<Long> existing = service.loadExisting(task, batch, USER_IDS);

        assertTrue(existing.isEmpty());
        assertTrue(existing.add(99L), "返回的集合应可变");
        verifyNoInteractions(userCouponMapper);
        CouponTaskBatch written = captureBatchUpdate();
        assertSame(batch, written, "回写的是传入的整实体");
        assertEquals(Integer.valueOf(0), written.getExistingCount());
        verifyNoInteractions(templateMapper);
    }

    @Test
    @DisplayName("E-2 首次处理（reserved=0 + PENDING）：同样不查库，existingCount=0")
    void loadExistingSkipsQueryWhenReservedZeroAndPending() {
        CouponTaskBatch batch = batch(0, CouponTaskBatch.PENDING);

        assertTrue(service.loadExisting(task(null, 0), batch, USER_IDS).isEmpty());

        verifyNoInteractions(userCouponMapper);
        assertEquals(Integer.valueOf(0), captureBatchUpdate().getExistingCount());
    }

    @Test
    @DisplayName("E-3 重试（reserved>0）：查一次已发，但不回写 existingCount")
    void loadExistingQueriesOnRetryWithoutOverwriting() {
        when(userCouponMapper.selectExistingRootUsers(ROOT_TASK_ID, USER_IDS)).thenReturn(List.of(11L));

        Set<Long> existing = service.loadExisting(task(null, 0), batch(5, CouponTaskBatch.PENDING), USER_IDS);

        assertEquals(Set.of(11L), existing);
        verify(userCouponMapper, times(1)).selectExistingRootUsers(ROOT_TASK_ID, USER_IDS);
        verify(batchMapper, never()).updateById(any(CouponTaskBatch.class));
    }

    @Test
    @DisplayName("E-4 续传子任务（parentTaskId 非 null）：查一次并按结果去重后回写")
    void loadExistingQueriesForChildTask() {
        when(userCouponMapper.selectExistingRootUsers(ROOT_TASK_ID, USER_IDS)).thenReturn(List.of(11L, 12L));

        Set<Long> existing = service.loadExisting(task(SUB_TASK_PARENT_ID, 0),
                batch(0, CouponTaskBatch.PENDING), USER_IDS);

        assertEquals(Set.of(11L, 12L), existing);
        assertEquals(Integer.valueOf(2), captureBatchUpdate().getExistingCount());
    }

    @Test
    @DisplayName("E-5 批次已处理（status=PROCESSING）：非首次，查一次并回写")
    void loadExistingQueriesWhenBatchNotPending() {
        when(userCouponMapper.selectExistingRootUsers(ROOT_TASK_ID, USER_IDS)).thenReturn(List.of(11L));

        service.loadExisting(task(null, 0), batch(0, CouponTaskBatch.PROCESSING), USER_IDS);

        verify(userCouponMapper, times(1)).selectExistingRootUsers(ROOT_TASK_ID, USER_IDS);
        assertEquals(Integer.valueOf(1), captureBatchUpdate().getExistingCount());
    }

    @Test
    @DisplayName("E-6 查询结果去重：重复 id 只算一次，existingCount=去重后 size")
    void loadExistingDeduplicatesResults() {
        when(userCouponMapper.selectExistingRootUsers(ROOT_TASK_ID, USER_IDS))
                .thenReturn(List.of(11L, 11L, 12L));

        Set<Long> existing = service.loadExisting(task(SUB_TASK_PARENT_ID, 0),
                batch(0, CouponTaskBatch.PENDING), USER_IDS);

        assertEquals(2, existing.size());
        assertEquals(Set.of(11L, 12L), existing);
        assertEquals(Integer.valueOf(2), captureBatchUpdate().getExistingCount());
    }

    @Test
    @DisplayName("E-7 查询结果为空：返回空集合，existingCount 写 0")
    void loadExistingWritesZeroForEmptyResult() {
        when(userCouponMapper.selectExistingRootUsers(ROOT_TASK_ID, USER_IDS)).thenReturn(List.of());

        assertTrue(service.loadExisting(task(SUB_TASK_PARENT_ID, 0), batch(0, CouponTaskBatch.PENDING), USER_IDS)
                .isEmpty());

        assertEquals(Integer.valueOf(0), captureBatchUpdate().getExistingCount());
    }

    @Test
    @DisplayName("E-8 非首次 + reserved=0：回写只被 reserved≠0 挡住，这里必须写")
    void loadExistingWritesWhenReservedZero() {
        when(userCouponMapper.selectExistingRootUsers(ROOT_TASK_ID, USER_IDS)).thenReturn(List.of(11L));

        service.loadExisting(task(SUB_TASK_PARENT_ID, 0), batch(0, CouponTaskBatch.PENDING), USER_IDS);

        verify(batchMapper, times(1)).updateById(any(CouponTaskBatch.class));
    }

    @Test
    @DisplayName("E-9 非首次 + 空 userIds：仍查一次（空 IN 列表交给 Mapper）")
    void loadExistingQueriesWithEmptyUserIds() {
        when(userCouponMapper.selectExistingRootUsers(ROOT_TASK_ID, List.of())).thenReturn(List.of());

        Set<Long> existing = service.loadExisting(task(SUB_TASK_PARENT_ID, 0),
                batch(0, CouponTaskBatch.PENDING), List.of());

        assertTrue(existing.isEmpty());
        verify(userCouponMapper, times(1)).selectExistingRootUsers(ROOT_TASK_ID, List.of());
    }

    @Test
    @DisplayName("E-10 查询返回 null（mock 边界）：抛 NPE，不回写")
    void loadExistingFailsWhenQueryReturnsNull() {
        when(userCouponMapper.selectExistingRootUsers(ROOT_TASK_ID, USER_IDS)).thenReturn(null);

        assertThrows(NullPointerException.class,
                () -> service.loadExisting(task(SUB_TASK_PARENT_ID, 0), batch(0, CouponTaskBatch.PENDING),
                        USER_IDS));

        verify(batchMapper, never()).updateById(any(CouponTaskBatch.class));
    }

    // --------------------------------------------------------------- loadUsers

    @Test
    @DisplayName("U-1 正常批量取用户：id→User，一次 selectByIds")
    void loadUsersQueriesBatch() {
        User first = user(11L);
        User second = user(12L);
        when(userMapper.selectByIds(any())).thenReturn(List.of(first, second));

        Map<Long, User> users = service.loadUsers(USER_IDS);

        assertEquals(Map.of(11L, first, 12L, second), users);
        assertSame(first, users.get(11L));
        ArgumentCaptor<Collection<Serializable>> idsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(userMapper, times(1)).selectByIds(idsCaptor.capture());
        assertEquals(List.of(11L, 12L), new ArrayList<>(idsCaptor.getValue()));
    }

    @Test
    @DisplayName("U-2 空入参：返回空 HashMap，不查库（可写）")
    void loadUsersReturnsMutableEmptyMap() {
        Map<Long, User> users = service.loadUsers(List.of());

        assertTrue(users.isEmpty());
        users.put(11L, user(11L));
        assertEquals(1, users.size(), "空结果应是可变 HashMap");
        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("U-3 重复 id 覆盖：Map 只留一条，值为后者")
    void loadUsersOverwritesDuplicateIds() {
        User first = user(11L);
        User second = user(11L);
        when(userMapper.selectByIds(any())).thenReturn(List.of(first, second));

        Map<Long, User> users = service.loadUsers(List.of(11L, 11L));

        assertEquals(1, users.size());
        assertSame(second, users.get(11L));
    }

    @Test
    @DisplayName("U-4 查询返回 null（mock 边界）：抛 NPE")
    void loadUsersFailsWhenQueryReturnsNull() {
        when(userMapper.selectByIds(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.loadUsers(USER_IDS));
    }

    @Test
    @DisplayName("U-5 部分用户不存在：Map 缺键，调用方需自行判空")
    void loadUsersKeepsMissingUsersAbsent() {
        when(userMapper.selectByIds(any())).thenReturn(List.of(user(11L)));

        Map<Long, User> users = service.loadUsers(USER_IDS);

        assertEquals(Set.of(11L), users.keySet());
        assertNull(users.get(12L));
    }

    // --------------------------------------------------------------- loadOwned

    @Test
    @DisplayName("O-1 本券首次发放（templateIssuedBefore=0）：返回不可变 Map.of()，不查已领")
    void loadOwnedReturnsImmutableEmptyMapOnFirstIssue() {
        Map<Long, Integer> owned = service.loadOwned(task(null, 0), tpl(2), USER_IDS);

        assertTrue(owned.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> owned.put(11L, 1));
        verifyNoInteractions(userCouponMapper);
    }

    @Test
    @DisplayName("O-2 历史上发过（templateIssuedBefore>0）：查一次已领并解析 userId/cnt")
    void loadOwnedQueriesTemplateCounts() {
        when(userCouponMapper.selectTemplateCounts(TEMPLATE_ID, USER_IDS))
                .thenReturn(List.of(countRow("userId", "cnt", 11L, 2)));

        Map<Long, Integer> owned = service.loadOwned(task(null, 50), tpl(2), USER_IDS);

        assertEquals(Map.of(11L, 2), owned);
        verify(userCouponMapper, times(1)).selectTemplateCounts(TEMPLATE_ID, USER_IDS);
    }

    @Test
    @DisplayName("O-3 templateIssuedBefore 为 null：视为非首次，查一次并返回空 Map")
    void loadOwnedQueriesWhenIssuedBeforeNull() {
        when(userCouponMapper.selectTemplateCounts(TEMPLATE_ID, USER_IDS)).thenReturn(List.of());

        Map<Long, Integer> owned = service.loadOwned(task(null, null), tpl(2), USER_IDS);

        assertTrue(owned.isEmpty());
        verify(userCouponMapper, times(1)).selectTemplateCounts(TEMPLATE_ID, USER_IDS);
    }

    @Test
    @DisplayName("O-4 非首次 + 空 userIds：返回空 HashMap，不查库（可写）")
    void loadOwnedReturnsMutableEmptyMapForEmptyUsers() {
        Map<Long, Integer> owned = service.loadOwned(task(null, 50), tpl(2), List.of());

        assertTrue(owned.isEmpty());
        owned.put(11L, 1);
        assertEquals(1, owned.size(), "非首次的空结果应是可变 HashMap");
        verifyNoInteractions(userCouponMapper);
    }

    @Test
    @DisplayName("O-5 查询返回 null（mock 边界）：抛 NPE")
    void loadOwnedFailsWhenQueryReturnsNull() {
        when(userCouponMapper.selectTemplateCounts(TEMPLATE_ID, USER_IDS)).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.loadOwned(task(null, 50), tpl(2), USER_IDS));
    }

    @ParameterizedTest(name = "idKey={0}, cntKey={1}")
    @MethodSource("countRowKeyCases")
    @DisplayName("O-6 行 key 兼容：userId/user_id 与 cnt/CNT 四种组合都解析为 {11:2}")
    void loadOwnedAcceptsRowKeyAliases(String idKey, String countKey) {
        when(userCouponMapper.selectTemplateCounts(TEMPLATE_ID, USER_IDS))
                .thenReturn(List.of(countRow(idKey, countKey, 11L, 2)));

        assertEquals(Map.of(11L, 2), service.loadOwned(task(null, 50), tpl(2), USER_IDS));
    }

    @Test
    @DisplayName("O-7 行值非 Number：强转抛 ClassCastException（不吞）")
    void loadOwnedFailsOnNonNumericRowValues() {
        Map<String, Object> row = new HashMap<>();
        row.put("userId", "11");
        row.put("cnt", "2");
        when(userCouponMapper.selectTemplateCounts(TEMPLATE_ID, USER_IDS)).thenReturn(List.of(row));

        assertThrows(ClassCastException.class, () -> service.loadOwned(task(null, 50), tpl(2), USER_IDS));
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("incompleteCountRows")
    @DisplayName("O-8 行缺值：缺 userId 或缺 cnt 的行被跳过，返回空 Map")
    void loadOwnedSkipsIncompleteRows(Map<String, Object> row) {
        when(userCouponMapper.selectTemplateCounts(TEMPLATE_ID, USER_IDS)).thenReturn(List.of(row));

        assertTrue(service.loadOwned(task(null, 50), tpl(2), USER_IDS).isEmpty());
    }

    // ---------------------------------------------------------------- limitOf

    @Test
    @DisplayName("L-1 限领正常：原值返回")
    void limitOfReturnsConfiguredLimit() {
        assertEquals(3, CouponTaskV2AudienceService.limitOf(tpl(3)));
    }

    @Test
    @DisplayName("L-2 限领为 null：兜成 1")
    void limitOfDefaultsNullToOne() {
        assertEquals(1, CouponTaskV2AudienceService.limitOf(tpl(null)));
    }

    @ParameterizedTest(name = "perUserLimit={0}")
    @ValueSource(ints = {0, -5})
    @DisplayName("L-3 限领非正数：兜成 1")
    void limitOfDefaultsNonPositiveToOne(int perUserLimit) {
        assertEquals(1, CouponTaskV2AudienceService.limitOf(tpl(perUserLimit)));
    }

    @Test
    @DisplayName("L-4 限领为 1：原值返回（边界不特殊处理）")
    void limitOfReturnsOne() {
        assertEquals(1, CouponTaskV2AudienceService.limitOf(tpl(1)));
    }

    // ---------------------------------------------------------------- helpers

    private CouponTaskBatch captureBatchUpdate() {
        ArgumentCaptor<CouponTaskBatch> batchCaptor = ArgumentCaptor.forClass(CouponTaskBatch.class);
        verify(batchMapper, times(1)).updateById(batchCaptor.capture());
        return batchCaptor.getValue();
    }

    private static Map<String, Object> countRow(String idKey, String countKey, Long userId, Integer count) {
        Map<String, Object> row = new HashMap<>();
        row.put(idKey, userId);
        row.put(countKey, count);
        return row;
    }

    private static CouponTask task(Long parentTaskId, Integer templateIssuedBefore) {
        CouponTask task = new CouponTask();
        task.setId(ROOT_TASK_ID);
        task.setRootTaskId(ROOT_TASK_ID);
        task.setParentTaskId(parentTaskId);
        task.setTemplateIssuedBefore(templateIssuedBefore);
        return task;
    }

    private static CouponTaskBatch batch(Integer reservedCount, Integer status) {
        CouponTaskBatch batch = new CouponTaskBatch();
        batch.setId(1L);
        batch.setTaskId(ROOT_TASK_ID);
        batch.setReservedCount(reservedCount);
        batch.setStatus(status);
        return batch;
    }

    private static CouponTemplate tpl(Integer perUserLimit) {
        CouponTemplate template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setPerUserLimit(perUserLimit);
        return template;
    }

    private static User user(Long id) {
        User user = new User();
        user.setId(id);
        return user;
    }

    private static Stream<Arguments> countRowKeyCases() {
        return Stream.of(
                Arguments.of("userId", "cnt"),
                Arguments.of("user_id", "cnt"),
                Arguments.of("userId", "CNT"),
                Arguments.of("user_id", "CNT"));
    }

    private static Stream<Arguments> incompleteCountRows() {
        Map<String, Object> missingCount = new HashMap<>();
        missingCount.put("userId", 11L);
        Map<String, Object> missingId = new HashMap<>();
        missingId.put("cnt", 2);
        return Stream.of(
                Arguments.of(missingCount),
                Arguments.of(missingId));
    }
}
