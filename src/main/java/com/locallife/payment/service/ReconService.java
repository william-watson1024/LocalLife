package com.locallife.payment.service;

import com.locallife.payment.entity.ReconDiff;
import com.locallife.payment.gateway.BillRow;
import com.locallife.payment.mapper.ReconDiffMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/**
 * 对账任务：比对渠道账单与本地流水，并把差异落库。
 * <p>
 * 比对本身在 {@link ReconMatcher}，后台查询/人工标记在 {@link ReconQueryService}；
 * 这里只负责一次对账的编排与「同一天重跑不重复堆积」的落库语义。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReconService {

    private final ReconMatcher matcher;
    private final ReconDiffMapper diffMapper;

    public record Summary(int channelCount, int localCount, int diffCount) {
    }

    public Summary compare(String channel, LocalDate billDate, List<BillRow> channelRows) {
        ReconMatcher.Matched matched = matcher.match(channel, billDate, channelRows);
        int saved = persist(matched.diffs());
        log.info("[对账] date={} channel={} 渠道={} 本地={} 差异={} 新入库={}",
                billDate, channel, channelRows.size(), matched.localCount(),
                matched.diffs().size(), saved);
        return new Summary(channelRows.size(), matched.localCount(), matched.diffs().size());
    }

    /** 落库差异；同一天重跑撞唯一键说明这条差异已经记过了，跳过即可。 */
    private int persist(List<ReconDiff> diffs) {
        int saved = 0;
        for (ReconDiff diff : diffs) {
            try {
                diffMapper.insert(diff);
                saved++;
            } catch (DuplicateKeyException e) {
                // 同一天重跑：这条差异已经记过了
            }
        }
        return saved;
    }
}
