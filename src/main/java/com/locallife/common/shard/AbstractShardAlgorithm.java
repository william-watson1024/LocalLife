package com.locallife.common.shard;

import lombok.Getter;
import org.apache.shardingsphere.sharding.api.sharding.standard.PreciseShardingValue;
import org.apache.shardingsphere.sharding.api.sharding.standard.RangeShardingValue;
import org.apache.shardingsphere.sharding.api.sharding.standard.StandardShardingAlgorithm;

import java.util.Collection;
import java.util.Properties;

/**
 * 标准分片算法的公共部分：把「算片号」和「在可用目标里挑一个」分开，
 * 子类只回答两件事——值从哪来、落到库还是表。
 */
public abstract class AbstractShardAlgorithm<T extends Comparable<?>> implements StandardShardingAlgorithm<T> {

    @Getter
    private Properties props = new Properties();

    @Override
    public void init(Properties props) {
        this.props = props;
    }

    @Override
    public String getType() {
        return "CLASS_BASED";
    }

    /** 由具体值算出物理片号；算不出来返回 null，交给调用方抛错。 */
    protected abstract Integer physicalShard(T value);

    /** true 表示算库名，false 表示算表名。 */
    protected abstract boolean database();

    @Override
    public String doSharding(Collection<String> availableTargetNames, PreciseShardingValue<T> shardingValue) {
        Integer physical = physicalShard(shardingValue.getValue());
        if (physical == null) {
            throw new IllegalArgumentException("无法计算分片: " + shardingValue.getLogicTableName()
                    + " column=" + shardingValue.getColumnName() + " value=" + shardingValue.getValue());
        }
        String target = database()
                ? ShardRule.dataSourceName(physical)
                : ShardRule.tableName(shardingValue.getLogicTableName(), physical);
        if (!availableTargetNames.contains(target)) {
            throw new IllegalStateException("分片目标不存在: " + target);
        }
        return target;
    }

    @Override
    public Collection<String> doSharding(Collection<String> availableTargetNames,
                                         RangeShardingValue<T> shardingValue) {
        // 分片键上的范围查询没有意义（会退化成全分片扫描），这里明确拒绝，
        // 让问题在开发期暴露，而不是悄悄变成 64 次全表扫描。
        throw new UnsupportedOperationException("不支持分片键上的范围查询: "
                + shardingValue.getLogicTableName() + "." + shardingValue.getColumnName());
    }
}
