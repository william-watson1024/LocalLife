package com.locallife.order.job;

import com.alibaba.otter.canal.client.impl.SimpleCanalConnector;
import com.alibaba.otter.canal.protocol.CanalEntry;
import com.alibaba.otter.canal.protocol.Message;
import com.locallife.order.support.OrderIdempotencyCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;

/** 从已提交订单的 binlog 补写幂等结果，写入成功后才确认消费。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "order.canal.enabled", havingValue = "true")
public class OrderCacheCanalJob {

    private final OrderIdempotencyCache idempotency;
    private final RedissonClient redisson;

    @Value("${order.canal.host:127.0.0.1}")
    private String host;
    @Value("${order.canal.port:11111}")
    private int port;
    @Value("${order.canal.destination:orders}")
    private String destination;
    @Value("${order.canal.schema:locallife}")
    private String schema;
    @Value("${order.canal.batch-size:200}")
    private int batchSize;
    @Value("${order.canal.socket-timeout-ms:2000}")
    private int socketTimeoutMillis;

    @Scheduled(fixedDelayString = "${order.canal.interval-ms:1000}",
            initialDelayString = "${order.canal.initial-delay-ms:5000}")
    public void scheduled() {
        try {
            int completed = runOnce();
            if (completed > 0) {
                log.info("[下单缓存补偿] 已确认订单数={} destination={}", completed, destination);
            }
        } catch (Exception e) {
            // 本批未确认，下轮重连并 rollback，从上次确认位置继续读取。
            log.warn("[下单缓存补偿] 本轮失败，将重试 destination={}", destination, e);
        }
    }

    public int runOnce() throws Exception {
        RLock lock = redisson.getLock("lock:order:canal:" + destination);
        if (!lock.tryLock()) return 0;
        try {
            // 一轮一个连接，锁覆盖订阅、回退、写缓存和确认，多个应用实例可依次接手。
            SimpleCanalConnector connector = new SimpleCanalConnector(
                    new InetSocketAddress(host, port), "", "", destination);
            connector.setSoTimeout(socketTimeoutMillis);
            try {
                connector.connect();
                connector.subscribe(schema + "[.]orders");
                connector.rollback();
                Message message = connector.getWithoutAck(batchSize);
                if (message.getId() == -1) return 0;

                int completed = 0;
                for (CanalEntry.Entry entry : message.getEntries()) {
                    completed += completeOrders(entry);
                }
                connector.ack(message.getId());
                return completed;
            } finally {
                try {
                    connector.disconnect();
                } catch (RuntimeException e) {
                    log.warn("[下单缓存补偿] 关闭 Canal 连接失败 destination={}", destination, e);
                }
            }
        } finally {
            try {
                lock.unlock();
            } catch (RuntimeException e) {
                log.warn("[下单缓存补偿] 释放消费锁失败 destination={}", destination, e);
            }
        }
    }

    private int completeOrders(CanalEntry.Entry entry) throws Exception {
        if (entry.getEntryType() != CanalEntry.EntryType.ROWDATA
                || !schema.equals(entry.getHeader().getSchemaName())
                || !"orders".equals(entry.getHeader().getTableName())) {
            return 0;
        }
        CanalEntry.RowChange change = CanalEntry.RowChange.parseFrom(entry.getStoreValue());
        if (change.getIsDdl() || change.getEventType() != CanalEntry.EventType.INSERT) return 0;

        int completed = 0;
        for (CanalEntry.RowData row : change.getRowDatasList()) {
            Map<String, String> fields = new HashMap<>();
            for (CanalEntry.Column column : row.getAfterColumnsList()) {
                if (!column.getIsNull()) fields.put(column.getName(), column.getValue());
            }
            String requestId = fields.get("request_id");
            if (!StringUtils.hasText(requestId)) continue;
            Long userId = Long.valueOf(fields.get("user_id"));
            String orderNo = fields.get("order_no");
            if (!StringUtils.hasText(orderNo)) {
                throw new IllegalStateException("订单插入事件缺少订单号");
            }
            idempotency.complete(userId, requestId, orderNo);
            completed++;
        }
        return completed;
    }
}
