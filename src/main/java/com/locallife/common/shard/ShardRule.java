package com.locallife.common.shard;

/**
 * 分片契约：一处定义，代码、配置、验收脚本都用它。
 *
 * <pre>
 *   逻辑片 L = user_id % 1024          （写进订单号尾部 4 位）
 *   物理片 P = L % 64
 *   库     = ds{P / 32}  → locallife_0 / locallife_1
 *   表     = &lt;逻辑表&gt;_{P % 32}
 * </pre>
 *
 * <p>逻辑片和物理片分开，是为了扩容：64 → 128 时只改 {@link #PHYSICAL_SHARDS} 并迁移数据，
 * 订单号里的逻辑片不变，历史单号照样能路由。
 *
 * <p>为什么 P / 32 而不是 P % 2：让日志里的库表名连起来就能看出是第几片，
 * 排查时不用再心算一次。
 */
public final class ShardRule {

    /** 逻辑分片数，与 {@code OrderNoGenerator.LOGICAL_SHARDS} 必须一致。 */
    public static final int LOGICAL_SHARDS = 1024;
    /** 物理分片数，扩容时改这里。 */
    public static final int PHYSICAL_SHARDS = 64;
    /** 每个 schema 里的表数。 */
    public static final int TABLES_PER_SCHEMA = 32;

    private ShardRule() {
    }

    public static int logicalShard(long userId) {
        return (int) Math.floorMod(userId, LOGICAL_SHARDS);
    }

    public static int physicalShard(int logicalShard) {
        return logicalShard % PHYSICAL_SHARDS;
    }

    public static String dataSourceName(int physicalShard) {
        return "ds" + (physicalShard / TABLES_PER_SCHEMA);
    }

    public static String tableName(String logicTable, int physicalShard) {
        // 不补零：ShardingSphere 的 ${0..31} 展开成 0..31，表名必须一致
        return logicTable + "_" + (physicalShard % TABLES_PER_SCHEMA);
    }

    public static boolean hasOrderNoGene(String orderNo) {
        return orderNo != null && orderNo.length() == 31
                && orderNo.chars().allMatch(c -> c >= '0' && c <= '9')
                && Integer.parseInt(orderNo.substring(27)) < LOGICAL_SHARDS;
    }

    /**
     * 从订单号尾部 4 位还原物理片号。支付回调、退款结算、超时关单只有单号，靠这个路由。
     *
     * @throws IllegalArgumentException 单号不带基因（历史单）或格式不对
     */
    public static int physicalShardOfOrderNo(String orderNo) {
        if (orderNo == null || orderNo.length() < 4) {
            throw new IllegalArgumentException("order_no 缺少分片基因: " + orderNo);
        }
        String tail = orderNo.substring(orderNo.length() - 4);
        try {
            return physicalShard(Integer.parseInt(tail));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("order_no 分片基因不是数字: " + orderNo);
        }
    }
}
