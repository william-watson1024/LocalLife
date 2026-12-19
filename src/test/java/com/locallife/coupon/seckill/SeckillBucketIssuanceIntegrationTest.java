package com.locallife.coupon.seckill;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.locallife.coupon.entity.CouponClaim;
import com.locallife.coupon.mapper.SeckillBucketMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.shardingsphere.driver.api.yaml.YamlShardingSphereDataSourceFactory;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 仅在已建表的独立双分库 MySQL 执行，显式指定 -Dseckill.issuance.it.port=测试端口。 */
@SpringJUnitConfig(SeckillBucketIssuanceIntegrationTest.Config.class)
@EnabledIfSystemProperty(named = "seckill.issuance.it.port", matches = "[1-9][0-9]{3,4}")
class SeckillBucketIssuanceIntegrationTest {
    private static final long TEMPLATE = 8300001L;

    @TestConfiguration
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = SeckillBucketMapper.class)
    @Import({SeckillBatchTemplateService.class, SeckillBatchStore.class, SeckillBatchAllocator.class,
            SeckillBatchWriter.class, SeckillBatchEventPublisher.class})
    static class Config {
        @Bean
        DataSource dataSource() throws Exception {
            int port = Integer.getInteger("seckill.issuance.it.port");
            assertThat(port).isNotEqualTo(3306).isLessThanOrEqualTo(65535);
            String yaml = new ClassPathResource("sharding.yaml").getContentAsString(StandardCharsets.UTF_8);
            String endpoint = "jdbc:mysql://127.0.0.1:3306/";
            assertThat(yaml.lines().filter(line -> line.contains("jdbcUrl:")).toList())
                    .hasSize(3).allMatch(line -> line.contains(endpoint));
            String isolated = yaml.replace(endpoint, "jdbc:mysql://127.0.0.1:" + port + "/")
                    .replace("sql-show: false", "sql-show: true");
            return YamlShardingSphereDataSourceFactory.createDataSource(isolated.getBytes(StandardCharsets.UTF_8));
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource source) throws Exception {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            return factory.getObject();
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
    }

    @Autowired DataSourceTransactionManager manager;
    @Autowired SeckillBatchWriter writer;
    @Autowired SeckillBucketMapper buckets;
    @Autowired DataSource dataSource;

    @ParameterizedTest
    @CsvSource({"31,0", "32,1"})
    void batchRollsBackAsOneUnitAndRetryIsIdempotent(int shard, int bucket) {
        JdbcTemplate sql = new JdbcTemplate(dataSource);
        long user = 640000L + shard;
        var batch = new SeckillClaimBatch(TEMPLATE, shard, List.of(message(user), message(user + 64)));
        assertThat(buckets.available(TEMPLATE, 0)).isNull();
        assertThat(buckets.available(TEMPLATE, 1)).isNull();
        sql.update("INSERT INTO coupon_template (id,title,total_count,discount_amount,sale_mode) " +
                "VALUES (?, 'issuance-it', 6, 1, 2)", TEMPLATE);
        try {
            buckets.init(TEMPLATE, 0, 3);
            buckets.init(TEMPLATE, 1, 3);
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                assertThat(writer.persist(batch)).extracting(CouponClaim::getStatus)
                        .containsExactly(CouponClaim.SUCCESS, CouponClaim.SUCCESS);
                verifyRows(sql, batch, bucket, 2);
                status.setRollbackOnly();
            });
            verifyRows(sql, batch, bucket, 0);

            var issued = writer.persist(batch);
            assertThat(writer.persist(batch)).extracting(CouponClaim::getUserCouponId)
                    .containsExactlyElementsOf(issued.stream().map(CouponClaim::getUserCouponId).toList());
            verifyRows(sql, batch, bucket, 2);
            assertThat(sql.queryForObject("SELECT issued_count FROM coupon_template WHERE id=?",
                    Integer.class, TEMPLATE)).isZero();
        } finally {
            for (var msg : batch.messages()) {
                sql.update("DELETE FROM coupon_claim WHERE user_id=? AND claim_id=?", msg.userId(), msg.claimId());
                sql.update("DELETE FROM user_coupon WHERE user_id=? AND template_id=?", msg.userId(), TEMPLATE);
            }
            for (int id : List.of(0, 1)) {
                sql.update("DELETE FROM coupon_stock_bucket WHERE template_id=? AND bucket_id=?", TEMPLATE, id);
            }
            sql.update("DELETE FROM coupon_template WHERE id=?", TEMPLATE);
        }
    }

    private void verifyRows(JdbcTemplate sql, SeckillClaimBatch batch, int bucket, int total) {
        assertThat(buckets.issued(TEMPLATE, bucket)).isEqualTo((long) total);
        assertThat(buckets.issued(TEMPLATE, 1 - bucket)).isZero();
        for (var msg : batch.messages()) {
            for (String table : List.of("coupon_claim", "user_coupon")) {
                Integer count = sql.queryForObject("SELECT COUNT(*) FROM " + table +
                        " WHERE user_id=? AND template_id=?", Integer.class, msg.userId(), TEMPLATE);
                assertThat(count).isEqualTo(total == 0 ? 0 : 1);
            }
        }
    }

    private SeckillClaimMessage message(long user) {
        return new SeckillClaimMessage(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                user, TEMPLATE, System.currentTimeMillis(), 0, 1, 1, 1L, BigDecimal.TEN, BigDecimal.ONE, 1);
    }
}
