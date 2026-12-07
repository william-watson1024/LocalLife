package com.locallife.common.support;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.springframework.util.StringUtils;

/**
 * 列表关键词的归一化：去首尾空白，空白串按「不筛选」处理，超过 64 字符报参数错误。
 * <p>
 * 管理端多个列表接口的 keyword 口径一致（trim 后仍按 64 上限校验，超长直接报错而不是静默截断），
 * 集中在这里避免每处再抄一遍 trim + 长度校验。
 */
public final class SearchKeyword {

    /** 与前端输入上限及各表 keyword 列一致。 */
    private static final int MAX_LENGTH = 64;

    private SearchKeyword() {}

    /** 返回归一化后的关键词；没有有效输入时返回 null 表示不加筛选条件。 */
    public static String normalize(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.length() > MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return kw;
    }
}
