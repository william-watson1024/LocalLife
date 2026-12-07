package com.locallife.merchant.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;

/**
 * 商户门店资料与开业状态。
 * <p>
 * merchantId 由 Controller 从商户 token（{@code MerchantContext}）取，请求体里没有 id 字段；
 * 所有读写都只针对本店，避免 A 店改到 B 店的资料。
 * <p>
 * 这里不碰 {@code merchant.status}：它仍是平台账号状态（0 停用 / 1 正常），
 * 商户能否登录、拦截器是否放行只由它决定。开业状态是独立的 {@code open_status}：
 * 0 待开业 / 1 营业中 / 2 停业，C 端只展示营业中的店。
 */
@Service
@RequiredArgsConstructor
public class MerchantProfileService {

    /** 新注册是 0；API 不允许把店改回「待开业」，只允许开业或停业。 */
    public static final int OPEN_STATUS_PENDING = 0;
    public static final int OPEN_STATUS_OPEN = 1;
    public static final int OPEN_STATUS_CLOSED = 2;

    private final MerchantMapper merchantMapper;

    public record UpdateProfileRequest(
            @NotBlank(message = "请输入店铺名称")
            @Size(min = 2, max = 64, message = "店铺名称为 2-64 个字符") String name,
            @NotBlank(message = "请输入品类")
            @Size(max = 32, message = "品类最多 32 个字符") String category,
            @NotBlank(message = "请输入店铺地址")
            @Size(max = 255, message = "地址最多 255 个字符") String address,
            @Size(max = 20, message = "联系电话最多 20 个字符") String phone,
            @Size(max = 32, message = "营业时间最多 32 个字符") String businessHours,
            @Size(max = 128, message = "标签最多 128 个字符") String tags,
            @NotNull(message = "请输入人均价格")
            @DecimalMin(value = "0", message = "人均价格不能小于 0")
            @DecimalMax(value = "999999.99", message = "人均价格不能超过 999999.99")
            @Digits(integer = 6, fraction = 2, message = "人均价格最多两位小数") BigDecimal avgPrice,
            @NotNull(message = "请选择是否有包间")
            @Min(value = 0, message = "包间标记不正确")
            @Max(value = 1, message = "包间标记不正确") Integer hasPrivateRoom,
            @NotNull(message = "请输入距地铁距离")
            @Min(value = 0, message = "距地铁距离不能小于 0")
            @Max(value = 999999, message = "距地铁距离不能超过 999999") Integer metroDistanceM,
            @NotNull(message = "请选择辣度")
            @Min(value = 0, message = "辣度不正确")
            @Max(value = 3, message = "辣度不正确") Integer spicyLevel) {}

    public record UpdateOpenStatusRequest(
            @NotNull(message = "请选择营业状态")
            @Min(value = 0, message = "营业状态不正确")
            @Max(value = 2, message = "营业状态不正确") Integer openStatus) {}

    /** 本店资料。C 端不可见的待开业/停业店铺也必须能读到，否则没法完善资料。 */
    public Merchant get(Long merchantId) {
        return requireOwned(merchantId);
    }

    /** 全量更新可编辑字段；rating 不让商家自己改，status 平台账号状态也不在这里改。 */
    public Merchant update(Long merchantId, UpdateProfileRequest req) {
        // @Size 校验的是原始字符串，" 店 " 这类首尾空格可能在 trim 后不足 2 个字符，这里再兜一次
        String name = req.name().trim();
        if (name.length() < 2) {
            throw new BizException(ResultCode.PARAM_ERROR, "店铺名称为 2-64 个字符");
        }

        Merchant patch = new Merchant();
        patch.setId(merchantId);
        patch.setName(name);
        patch.setCategory(req.category().trim());
        patch.setAddress(req.address().trim());
        patch.setPhone(normalize(req.phone()));
        patch.setBusinessHours(normalize(req.businessHours()));
        patch.setTags(normalize(req.tags()));
        patch.setAvgPrice(req.avgPrice());
        patch.setHasPrivateRoom(req.hasPrivateRoom());
        patch.setMetroDistanceM(req.metroDistanceM());
        patch.setSpicyLevel(req.spicyLevel());
        // id 来自 token，不存在「改到别家」的入口；影响 0 行只可能是本店已被删除
        int affected = merchantMapper.updateById(patch);
        if (affected == 0) {
            throw new BizException(ResultCode.NOT_FOUND, "merchant not found");
        }
        return requireOwned(merchantId);
    }

    /**
     * 开业/停业切换。
     * <p>
     * 允许 0 → 1（首次开业）、1 ↔ 2（营业/停业）；不允许手动设回 0，
     * 也不允许待开业店直接停业——停业是「开过业再休息」，没有开业记录的店没有这个语义。
     */
    public Merchant updateOpenStatus(Long merchantId, int openStatus) {
        validateTargetOpenStatus(openStatus);

        Merchant current = requireOwned(merchantId);
        validateTransition(current, openStatus);

        persistOpenStatus(merchantId, openStatus);
        return requireOwned(merchantId);
    }

    /** 只允许切到 1（营业中）/2（停业）：0 是注册时的初始态，不能由 API 写回。 */
    private static void validateTargetOpenStatus(int openStatus) {
        if (openStatus == OPEN_STATUS_PENDING) {
            throw new BizException(ResultCode.PARAM_ERROR, "不支持手动设置为待开业");
        }
        if (openStatus != OPEN_STATUS_OPEN && openStatus != OPEN_STATUS_CLOSED) {
            throw new BizException(ResultCode.PARAM_ERROR, "营业状态不正确");
        }
    }

    /** 停业是「开过业再休息」：没有开业记录的店不能直接停业。 */
    private static void validateTransition(Merchant current, int openStatus) {
        if (isPendingOpen(current) && openStatus != OPEN_STATUS_OPEN) {
            throw new BizException(ResultCode.PARAM_ERROR, "待开业店铺请先开业");
        }
    }

    private static boolean isPendingOpen(Merchant merchant) {
        return merchant.getOpenStatus() == null || merchant.getOpenStatus() == OPEN_STATUS_PENDING;
    }

    private void persistOpenStatus(Long merchantId, int openStatus) {
        Merchant patch = new Merchant();
        patch.setId(merchantId);
        patch.setOpenStatus(openStatus);
        // id 来自 token，不存在「改到别家」的入口；影响 0 行只可能是本店已被删除
        int affected = merchantMapper.updateById(patch);
        if (affected == 0) {
            throw new BizException(ResultCode.NOT_FOUND, "merchant not found");
        }
    }

    private Merchant requireOwned(Long merchantId) {
        Merchant merchant = merchantId == null ? null : merchantMapper.selectById(merchantId);
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "merchant not found");
        }
        return merchant;
    }

    private String normalize(String value) {
        return StringUtils.hasText(value) ? value.trim() : "";
    }
}
