package com.locallife.coupon.task;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 定向发券的可调参数；默认值与 docs/200-业务需求/210 保持一致。 */
@Data
@Component
@ConfigurationProperties(prefix = "coupon.task")
public class CouponTaskProperties {

    private boolean enabled = true;
    /** v1 / v2；只决定哪个消费者 Bean 生效，任务表结构不变 */
    private String engine = "v2";
    private String topic = "coupon-task-execute";
    private String tag = "execute";
    private String dispatchTopic = "coupon-task-dispatch";
    private String dispatchBatchTag = "batch";
    private String dispatchEndTag = "end";
    private String consumerGroup = "ll-coupon-task";
    private String v1ConsumerGroup = "ll-coupon-task-v1";
    private String v2ReaderGroup = "ll-coupon-task-reader";
    private String v2DispatchGroup = "ll-coupon-task-dispatch";
    private long sendTimeoutMs = 3000;
    private int batchSize = 5000;
    private int maxUsers = 100000;
    private int v1MaxUsers = 1000;
    private String storageDir = "data/coupon-task";
    private long fileMaxBytes = 10 * 1024 * 1024L;
    private long progressTtlHours = 168;
    private long stockTtlHours = 168;
}
