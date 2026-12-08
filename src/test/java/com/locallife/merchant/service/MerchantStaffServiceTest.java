package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商家员工服务的单元测试：本店归属、自己改自己的边界、最后店长保护与密码只落 hash。
 * <p>
 * 员工账号决定谁能进商家后台：list 必须按 merchant_id 过滤且不泄露 passwordHash；update 的
 * “不能改自己角色/禁用自己/最后一个店长”是权限兜底，patch 只能来自字段白名单；resetPassword
 * 又必须复用同一套归属校验。这里按 23 个规格测试点锁定异常码/文案、落库字段与 Wrapper 条件。
 */
class MerchantStaffServiceTest {

    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final long MERCHANT_ID = 5L;

    private MerchantStaffMapper staffMapper;
    private PasswordEncoder passwordEncoder;
    private MerchantStaffService service;

    /**
     * 纯单元测试不启动 Spring，MyBatis-Plus 解析 lambda 列名前必须先注册 MerchantStaff 表元数据。
     */
    @BeforeAll
    static void initMerchantStaffTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), MerchantStaff.class);
    }

    @BeforeEach
    void setUp() {
        staffMapper = mock(MerchantStaffMapper.class);
        passwordEncoder = mock(PasswordEncoder.class);
        service = new MerchantStaffService(staffMapper, passwordEncoder);
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("LS-1 本店员工列表：按 merchant_id 过滤、role/id 升序，字段逐一映射")
    void listReturnsOwnStaffOrderedByRoleAndId() {
        MerchantStaff owner = staff(1L, MERCHANT_ID, "店长", "13800000001", MerchantStaff.ROLE_OWNER,
                MerchantStaff.ENABLED);
        MerchantStaff clerk = staff(2L, MERCHANT_ID, "店员", "13800000002", MerchantStaff.ROLE_STAFF,
                MerchantStaff.ENABLED);
        when(staffMapper.selectList(any())).thenReturn(List.of(owner, clerk));

        List<MerchantStaffService.StaffRow> rows = service.list(MERCHANT_ID);

        assertEquals(List.of(rowOf(owner), rowOf(clerk)), rows);
        ArgumentCaptor<Wrapper<MerchantStaff>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(staffMapper, times(1)).selectList(wrapperCaptor.capture());
        AbstractWrapper<MerchantStaff, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment().toUpperCase();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("MERCHANT_ID"));
        assertEquals(1, params.size());
        assertTrue(params.containsValue(MERCHANT_ID));
        assertEquals(List.of("ROLE ASC", "ID ASC"), orderByColumns(wrapper.getSqlSegment()));
    }

    @Test
    @DisplayName("LS-2 Mapper 返回空列表：返回空列表，不是 null")
    void listReturnsEmptyList() {
        when(staffMapper.selectList(any())).thenReturn(List.of());

        List<MerchantStaffService.StaffRow> rows = service.list(MERCHANT_ID);

        assertTrue(rows.isEmpty());
    }

    @Test
    @DisplayName("LS-3 merchantId 为 null：条件构造为 merchant_id = null，不抛异常")
    void listWithNullMerchantIdKeepsNullCondition() {
        when(staffMapper.selectList(any())).thenReturn(List.of());

        List<MerchantStaffService.StaffRow> rows = service.list(null);

        assertTrue(rows.isEmpty());
        ArgumentCaptor<Wrapper<MerchantStaff>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(staffMapper, times(1)).selectList(wrapperCaptor.capture());
        AbstractWrapper<MerchantStaff, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("merchant_id"));
        assertTrue(params.isEmpty() || params.containsValue(null), "merchant_id 条件值为 null");
    }

    @Test
    @DisplayName("LS-4 Mapper 异常：原样传播")
    void listPropagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db down");
        when(staffMapper.selectList(any())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> service.list(MERCHANT_ID));

        assertEquals(failure, thrown);
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("CR-1 正常创建：手机号全局查重、trim、落 hash/status=0，直接返回 insert 后的行")
    void createPersistsTrimmedStaffWithHashedPassword() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode("secret1")).thenReturn("hash");
        doAnswer(invocation -> {
            MerchantStaff staff = invocation.getArgument(0);
            staff.setId(10L);
            staff.setCreatedAt(CREATED_AT);
            return 1;
        }).when(staffMapper).insert(any(MerchantStaff.class));
        MerchantStaffService.CreateStaffRequest request =
                new MerchantStaffService.CreateStaffRequest(" 13800138000 ", " 张三 ", "secret1", 2);

        MerchantStaffService.StaffRow row = service.create(MERCHANT_ID, request);

        assertEquals(new MerchantStaffService.StaffRow(10L, "张三", "13800138000", 2, 0, CREATED_AT), row);
        ArgumentCaptor<MerchantStaff> insertCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).insert(insertCaptor.capture());
        MerchantStaff inserted = insertCaptor.getValue();
        assertEquals(MERCHANT_ID, inserted.getMerchantId());
        assertEquals("13800138000", inserted.getPhone());
        assertEquals("张三", inserted.getName());
        assertEquals("hash", inserted.getPasswordHash());
        assertEquals(2, inserted.getRole());
        assertEquals(0, inserted.getStatus());
        verify(passwordEncoder, times(1)).encode("secret1");
        verify(staffMapper, never()).selectById(any());

        ArgumentCaptor<Wrapper<MerchantStaff>> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(staffMapper, times(1)).selectCount(countCaptor.capture());
        AbstractWrapper<MerchantStaff, ?, ?> countWrapper = detailOf(countCaptor.getValue());
        String countWhere = countWrapper.getSqlSegment();
        Map<String, Object> countParams = countWrapper.getParamNameValuePairs();
        assertTrue(countWhere.contains("phone"));
        assertEquals(1, countParams.size(), "查重只按手机号，不按 merchant");
        assertTrue(countParams.containsValue("13800138000"));
        assertFalse(countParams.containsValue(MERCHANT_ID));
    }

    @Test
    @DisplayName("CR-2 手机号已存在（预检）：BIZ_ERROR「该手机号已被使用」，不 encode 不 insert")
    void createRejectsExistingPhone() {
        when(staffMapper.selectCount(any())).thenReturn(1L);

        assertBizError(ResultCode.BIZ_ERROR, "该手机号已被使用",
                () -> service.create(MERCHANT_ID, createRequest("13800138000", "张三")));

        verifyNoInteractions(passwordEncoder);
        verify(staffMapper, never()).insert(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("CR-3 完整性异常兜底：非手机号冲突统一「数据冲突，请检查填写内容」")
    void createTranslatesIntegrityViolationToGenericConflict() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode("secret1")).thenReturn("hash");
        doThrow(new DataIntegrityViolationException("uk_phone"))
                .when(staffMapper).insert(any(MerchantStaff.class));

        assertBizError(ResultCode.BIZ_ERROR, "数据冲突，请检查填写内容",
                () -> service.create(MERCHANT_ID, createRequest("13800138000", "张三")));

        verify(staffMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("CR-4 姓名空白：PARAM_ERROR「姓名为 1-32 个字符」，查重已执行但不 encode/insert")
    void createRejectsBlankName() {
        when(staffMapper.selectCount(any())).thenReturn(0L);

        assertBizError(ResultCode.PARAM_ERROR, "姓名为 1-32 个字符",
                () -> service.create(MERCHANT_ID, createRequest("13800138000", "   ")));

        verify(staffMapper, times(1)).selectCount(any());
        verifyNoInteractions(passwordEncoder);
        verify(staffMapper, never()).insert(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("CR-5 手机号重复 + 姓名空白：手机号校验先命中「该手机号已被使用」")
    void createChecksPhoneBeforeName() {
        when(staffMapper.selectCount(any())).thenReturn(1L);

        assertBizError(ResultCode.BIZ_ERROR, "该手机号已被使用",
                () -> service.create(MERCHANT_ID, createRequest("13800138000", "")));

        verifyNoInteractions(passwordEncoder);
        verify(staffMapper, never()).insert(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("CR-6 非手机号完整性异常：不再误报手机号，统一数据冲突文案")
    void createMapsAnyIntegrityViolationToGenericConflict() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode("secret1")).thenReturn("hash");
        doThrow(new DataIntegrityViolationException("role cannot be null"))
                .when(staffMapper).insert(any(MerchantStaff.class));

        assertBizError(ResultCode.BIZ_ERROR, "数据冲突，请检查填写内容",
                () -> service.create(MERCHANT_ID, createRequest("13800138000", "张三")));
    }

    @Test
    @DisplayName("CR-7 编码失败：原样抛出，insert 从不调用")
    void createPropagatesEncoderFailure() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        RuntimeException failure = new RuntimeException("encoder down");
        when(passwordEncoder.encode("secret1")).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.create(MERCHANT_ID, createRequest("13800138000", "张三")));

        assertEquals(failure, thrown);
        verify(staffMapper, never()).insert(any(MerchantStaff.class));
    }

    // ----------------------------------------------------------------- update

    @Test
    @DisplayName("UP-1 只改姓名：patch 仅 id + name，回读 updated 行")
    void updateOnlyChangesName() {
        MerchantStaff target = staff(2L, MERCHANT_ID, "旧名", "13800000002", MerchantStaff.ROLE_STAFF,
                MerchantStaff.ENABLED);
        MerchantStaff updated = staff(2L, MERCHANT_ID, "新名", "13800000002", MerchantStaff.ROLE_STAFF,
                MerchantStaff.ENABLED);
        when(staffMapper.selectById(2L)).thenReturn(target, updated);
        when(staffMapper.updateById(any(MerchantStaff.class))).thenReturn(1);

        MerchantStaffService.StaffRow row = service.update(MERCHANT_ID, 9L, 2L,
                new MerchantStaffService.UpdateStaffRequest(" 新名 ", null, null));

        assertEquals(rowOf(updated), row);
        ArgumentCaptor<MerchantStaff> patchCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).updateById(patchCaptor.capture());
        MerchantStaff patch = patchCaptor.getValue();
        assertEquals(2L, patch.getId());
        assertEquals("新名", patch.getName());
        assertNull(patch.getRole());
        assertNull(patch.getStatus());
        assertNull(patch.getMerchantId());
        assertNull(patch.getPhone());
        assertNull(patch.getPasswordHash());
        verify(staffMapper, times(2)).selectById(2L);
        verify(staffMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("UP-2 三个字段全为 null：短路直接返回 target，不 update、不二次回读")
    void updateWithoutChangesShortCircuits() {
        MerchantStaff target = staff(2L, MERCHANT_ID, "店员", "13800000002", MerchantStaff.ROLE_STAFF,
                MerchantStaff.ENABLED);
        when(staffMapper.selectById(2L)).thenReturn(target);

        MerchantStaffService.StaffRow row = service.update(MERCHANT_ID, 9L, 2L,
                new MerchantStaffService.UpdateStaffRequest(null, null, null));

        assertEquals(rowOf(target), row);
        verify(staffMapper, times(1)).selectById(2L);
        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    @DisplayName("UP-1b 姓名为空串/纯空白：PARAM_ERROR「姓名为 1-32 个字符」，不 update")
    void updateRejectsBlankName(String blankName) {
        when(staffMapper.selectById(2L)).thenReturn(
                staff(2L, MERCHANT_ID, "店员", "13800000002", MerchantStaff.ROLE_STAFF, MerchantStaff.ENABLED));

        assertBizError(ResultCode.PARAM_ERROR, "姓名为 1-32 个字符",
                () -> service.update(MERCHANT_ID, 9L, 2L,
                        new MerchantStaffService.UpdateStaffRequest(blankName, null, null)));

        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
        verify(staffMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("UP-3 店长改自己的角色：BIZ_ERROR「不能修改自己的角色」")
    void updateRejectsOwnRoleChange() {
        MerchantStaff owner = owner(1L, MERCHANT_ID);
        when(staffMapper.selectById(1L)).thenReturn(owner);

        assertBizError(ResultCode.BIZ_ERROR, "不能修改自己的角色",
                () -> service.update(MERCHANT_ID, 1L, 1L,
                        new MerchantStaffService.UpdateStaffRequest(null, MerchantStaff.ROLE_STAFF, null)));

        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
        verify(staffMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("UP-4 店长禁用自己：BIZ_ERROR「不能禁用自己的账号」")
    void updateRejectsOwnDisable() {
        MerchantStaff owner = owner(1L, MERCHANT_ID);
        when(staffMapper.selectById(1L)).thenReturn(owner);

        assertBizError(ResultCode.BIZ_ERROR, "不能禁用自己的账号",
                () -> service.update(MERCHANT_ID, 1L, 1L,
                        new MerchantStaffService.UpdateStaffRequest(null, null, MerchantStaff.DISABLED)));

        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
        verify(staffMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("UP-4b 店长给自己传相同的 role/status：视为无改动，不写库不误报")
    void updateSkipsWhenSubmittedValuesUnchanged() {
        MerchantStaff target = owner(1L, MERCHANT_ID);
        when(staffMapper.selectById(1L)).thenReturn(target);

        MerchantStaffService.StaffRow row = service.update(MERCHANT_ID, 1L, 1L,
                new MerchantStaffService.UpdateStaffRequest(null, MerchantStaff.ROLE_OWNER, MerchantStaff.ENABLED));

        assertEquals(rowOf(target), row);
        verify(staffMapper, times(1)).selectById(1L);
        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
        verify(staffMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("UP-5 最后一个店长被降级/禁用：BIZ_ERROR「店铺至少需要保留一名店长」")
    void updateRejectsLosingLastOwner() {
        MerchantStaff owner = owner(1L, MERCHANT_ID);
        when(staffMapper.selectById(1L)).thenReturn(owner);
        when(staffMapper.selectCount(any())).thenReturn(0L);

        assertBizError(ResultCode.BIZ_ERROR, "店铺至少需要保留一名店长",
                () -> service.update(MERCHANT_ID, 9L, 1L,
                        new MerchantStaffService.UpdateStaffRequest(null, MerchantStaff.ROLE_STAFF, null)));
        assertBizError(ResultCode.BIZ_ERROR, "店铺至少需要保留一名店长",
                () -> service.update(MERCHANT_ID, 9L, 1L,
                        new MerchantStaffService.UpdateStaffRequest(null, null, MerchantStaff.DISABLED)));

        verify(staffMapper, times(2)).selectCount(any());
        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("UP-5b 目标已是禁用店长：降级/禁用不再触发最后店长保护")
    void updateAllowsDemotingDisabledOwner() {
        MerchantStaff disabledOwner = staff(1L, MERCHANT_ID, "店长", "13800000001",
                MerchantStaff.ROLE_OWNER, MerchantStaff.DISABLED);
        MerchantStaff updated = staff(1L, MERCHANT_ID, "店长", "13800000001",
                MerchantStaff.ROLE_STAFF, MerchantStaff.DISABLED);
        when(staffMapper.selectById(1L)).thenReturn(disabledOwner, updated);
        when(staffMapper.updateById(any(MerchantStaff.class))).thenReturn(1);

        MerchantStaffService.StaffRow row = service.update(MERCHANT_ID, 9L, 1L,
                new MerchantStaffService.UpdateStaffRequest(null, MerchantStaff.ROLE_STAFF, null));

        assertEquals(rowOf(updated), row);
        verify(staffMapper, never()).selectCount(any());
        verify(staffMapper, times(1)).updateById(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("UP-6 还有另一个启用店长：允许降级，计数条件含 merchant/role=1/status=0/id!=目标")
    void updateAllowsDemotionWhenAnotherOwnerExists() {
        MerchantStaff target = owner(1L, MERCHANT_ID);
        MerchantStaff updated = staff(1L, MERCHANT_ID, "店长", "13800000001", MerchantStaff.ROLE_STAFF,
                MerchantStaff.ENABLED);
        when(staffMapper.selectById(1L)).thenReturn(target, updated);
        when(staffMapper.selectCount(any())).thenReturn(1L);
        when(staffMapper.updateById(any(MerchantStaff.class))).thenReturn(1);

        MerchantStaffService.StaffRow row = service.update(MERCHANT_ID, 9L, 1L,
                new MerchantStaffService.UpdateStaffRequest(null, MerchantStaff.ROLE_STAFF, null));

        assertEquals(rowOf(updated), row);
        ArgumentCaptor<MerchantStaff> patchCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).updateById(patchCaptor.capture());
        assertEquals(1L, patchCaptor.getValue().getId());
        assertEquals(MerchantStaff.ROLE_STAFF, patchCaptor.getValue().getRole());
        assertNull(patchCaptor.getValue().getStatus());

        ArgumentCaptor<Wrapper<MerchantStaff>> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(staffMapper, times(1)).selectCount(countCaptor.capture());
        AbstractWrapper<MerchantStaff, ?, ?> wrapper = detailOf(countCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(where.contains("merchant_id"));
        assertTrue(where.contains("role"));
        assertTrue(where.contains("status"));
        assertTrue(hasIdExclusion(where), "必须排除目标店长自己");
        assertEquals(4, params.size());
        assertTrue(params.containsValue(MERCHANT_ID));
        assertTrue(params.containsValue(MerchantStaff.ROLE_OWNER));
        assertTrue(params.containsValue(MerchantStaff.ENABLED));
        assertTrue(params.containsValue(1L));
    }

    @Test
    @DisplayName("UP-7 目标不存在/跨店：统一 NOT_FOUND「员工不存在」，不写库不清点")
    void updateRejectsMissingOrForeignStaff() {
        MerchantStaff foreign = staff(2L, 6L, "别家店员", "13800000002", MerchantStaff.ROLE_STAFF,
                MerchantStaff.ENABLED);
        when(staffMapper.selectById(2L)).thenReturn(null, foreign);

        assertBizError(ResultCode.NOT_FOUND, "员工不存在",
                () -> service.update(MERCHANT_ID, 9L, 2L, new MerchantStaffService.UpdateStaffRequest("新名", null, null)));
        assertBizError(ResultCode.NOT_FOUND, "员工不存在",
                () -> service.update(MERCHANT_ID, 9L, 2L, new MerchantStaffService.UpdateStaffRequest("新名", null, null)));
        assertBizError(ResultCode.NOT_FOUND, "员工不存在",
                () -> service.update(MERCHANT_ID, 9L, null, new MerchantStaffService.UpdateStaffRequest("新名", null, null)));

        verify(staffMapper, times(2)).selectById(2L);
        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
        verify(staffMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("UP-8 更新后回读失败：NOT_FOUND「员工不存在」，update 已执行一次")
    void updateFailsWhenReadBackMissing() {
        MerchantStaff target = staff(2L, MERCHANT_ID, "旧名", "13800000002", MerchantStaff.ROLE_STAFF,
                MerchantStaff.ENABLED);
        when(staffMapper.selectById(2L)).thenReturn(target, null);
        when(staffMapper.updateById(any(MerchantStaff.class))).thenReturn(1);

        assertBizError(ResultCode.NOT_FOUND, "员工不存在",
                () -> service.update(MERCHANT_ID, 9L, 2L,
                        new MerchantStaffService.UpdateStaffRequest("新名", null, null)));

        verify(staffMapper, times(1)).updateById(any(MerchantStaff.class));
    }

    // ---------------------------------------------------------- resetPassword

    @Test
    @DisplayName("RP-1 正常重置：不校验状态/不限制自己，只 patch id + passwordHash，不回读")
    void resetPasswordHashesNewPassword() {
        MerchantStaff target = staff(2L, MERCHANT_ID, "店员", "13800000002", MerchantStaff.ROLE_STAFF,
                MerchantStaff.DISABLED);
        when(staffMapper.selectById(2L)).thenReturn(target);
        when(passwordEncoder.encode("newpass1")).thenReturn("newHash");
        when(staffMapper.updateById(any(MerchantStaff.class))).thenReturn(1);

        service.resetPassword(MERCHANT_ID, 2L, "newpass1");

        ArgumentCaptor<MerchantStaff> patchCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).updateById(patchCaptor.capture());
        MerchantStaff patch = patchCaptor.getValue();
        assertEquals(2L, patch.getId());
        assertEquals("newHash", patch.getPasswordHash());
        assertNull(patch.getMerchantId());
        assertNull(patch.getPhone());
        assertNull(patch.getName());
        assertNull(patch.getRole());
        assertNull(patch.getStatus());
        verify(staffMapper, times(1)).selectById(2L);
        verify(passwordEncoder, times(1)).encode("newpass1");
        verify(passwordEncoder, never()).matches(any(), any());
    }

    @Test
    @DisplayName("RP-2 目标不存在/跨店：NOT_FOUND「员工不存在」，不 encode 不更新")
    void resetPasswordRejectsMissingOrForeignStaff() {
        MerchantStaff foreign = staff(2L, 6L, "别家店员", "13800000002", MerchantStaff.ROLE_STAFF,
                MerchantStaff.ENABLED);
        when(staffMapper.selectById(2L)).thenReturn(null, foreign);

        assertBizError(ResultCode.NOT_FOUND, "员工不存在",
                () -> service.resetPassword(MERCHANT_ID, 2L, "newpass1"));
        assertBizError(ResultCode.NOT_FOUND, "员工不存在",
                () -> service.resetPassword(MERCHANT_ID, 2L, "newpass1"));
        assertBizError(ResultCode.NOT_FOUND, "员工不存在",
                () -> service.resetPassword(MERCHANT_ID, null, "newpass1"));

        verify(staffMapper, times(2)).selectById(2L);
        verifyNoInteractions(passwordEncoder);
        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("RP-3 编码失败：原样抛出，updateById 从不调用")
    void resetPasswordPropagatesEncoderFailure() {
        when(staffMapper.selectById(2L)).thenReturn(
                staff(2L, MERCHANT_ID, "店员", "13800000002", MerchantStaff.ROLE_STAFF, MerchantStaff.ENABLED));
        RuntimeException failure = new RuntimeException("encoder down");
        when(passwordEncoder.encode("newpass1")).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.resetPassword(MERCHANT_ID, 2L, "newpass1"));

        assertEquals(failure, thrown);
        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("RP-4 更新失败：原样抛出，encode 已执行")
    void resetPasswordPropagatesUpdateFailure() {
        when(staffMapper.selectById(2L)).thenReturn(
                staff(2L, MERCHANT_ID, "店员", "13800000002", MerchantStaff.ROLE_STAFF, MerchantStaff.ENABLED));
        when(passwordEncoder.encode("newpass1")).thenReturn("newHash");
        RuntimeException failure = new RuntimeException("db down");
        when(staffMapper.updateById(any(MerchantStaff.class))).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.resetPassword(MERCHANT_ID, 2L, "newpass1"));

        assertEquals(failure, thrown);
        verify(passwordEncoder, times(1)).encode("newpass1");
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<MerchantStaff, ?, ?> detailOf(Wrapper<MerchantStaff> wrapper) {
        return (AbstractWrapper<MerchantStaff, ?, ?>) wrapper;
    }

    private static boolean hasIdExclusion(String where) {
        return Pattern.compile("(?<![\\w])id\\s*(<>|!=)").matcher(where).find();
    }

    /**
     * 解析 ORDER BY 子句为“列 方向”列表，保证排序列与顺序完全一致，避免被
     * {@code merchant_id ASC} 之类的子串误命中。
     */
    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, "列表查询必须带 ORDER BY");
        return Arrays.stream(where.substring(orderByIndex + "ORDER BY".length()).split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private static MerchantStaffService.CreateStaffRequest createRequest(String phone, String name) {
        return new MerchantStaffService.CreateStaffRequest(phone, name, "secret1", MerchantStaff.ROLE_STAFF);
    }

    private static MerchantStaff owner(long id, long merchantId) {
        return staff(id, merchantId, "店长", "13800000001", MerchantStaff.ROLE_OWNER, MerchantStaff.ENABLED);
    }

    private static MerchantStaff staff(long id, long merchantId, String name, String phone, int role, Integer status) {
        MerchantStaff staff = new MerchantStaff();
        staff.setId(id);
        staff.setMerchantId(merchantId);
        staff.setPhone(phone);
        staff.setName(name);
        staff.setRole(role);
        staff.setPasswordHash("hash");
        staff.setStatus(status);
        staff.setCreatedAt(CREATED_AT);
        return staff;
    }

    private static MerchantStaffService.StaffRow rowOf(MerchantStaff staff) {
        return new MerchantStaffService.StaffRow(
                staff.getId(), staff.getName(), staff.getPhone(),
                staff.getRole(), staff.getStatus(), staff.getCreatedAt());
    }
}
