package com.locallife.common.shard;

import lombok.Getter;
import org.apache.shardingsphere.sharding.api.sharding.complex.ComplexKeysShardingAlgorithm;
import org.apache.shardingsphere.sharding.api.sharding.complex.ComplexKeysShardingValue;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** 订单优先按归属用户路由，仅有新单号时按尾基因路由。 */
public final class OrderLookupAlgorithm implements ComplexKeysShardingAlgorithm<Comparable<?>> {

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

    @Override
    public Collection<String> doSharding(Collection<String> availableTargets,
                                         ComplexKeysShardingValue<Comparable<?>> value) {
        Map<String, Collection<Comparable<?>>> columns = value.getColumnNameAndShardingValuesMap();
        Collection<Comparable<?>> users = columns.getOrDefault("user_id", Set.of());
        Set<Integer> shards = new LinkedHashSet<>();
        if (!users.isEmpty()) {
            for (Comparable<?> user : users) {
                shards.add(ShardRule.physicalShard(ShardRule.logicalShard(Long.parseLong(user.toString()))));
            }
        } else {
            for (Comparable<?> number : columns.getOrDefault("order_no", Set.of())) {
                String orderNo = number.toString();
                if (!ShardRule.hasOrderNoGene(orderNo)) {
                    return availableTargets;
                }
                shards.add(ShardRule.physicalShardOfOrderNo(orderNo));
            }
        }
        if (shards.isEmpty()) {
            return availableTargets;
        }

        Set<String> targets = new LinkedHashSet<>();
        for (int shard : shards) {
            String target = "database".equals(props.getProperty("target"))
                    ? ShardRule.dataSourceName(shard)
                    : ShardRule.tableName(value.getLogicTableName(), shard);
            if (!availableTargets.contains(target)) {
                throw new IllegalStateException("分片目标不存在: " + target);
            }
            targets.add(target);
        }
        return targets;
    }
}
