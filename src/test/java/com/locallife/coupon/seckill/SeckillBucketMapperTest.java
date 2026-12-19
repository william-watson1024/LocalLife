package com.locallife.coupon.seckill;

import com.locallife.coupon.mapper.SeckillBucketMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class SeckillBucketMapperTest {
    static SqlSession open(String table, String mapper) throws Exception {
        var source = new UnpooledDataSource("org.h2.Driver",
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL", "sa", "");
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), source));
        var ddl = Files.readString(Path.of("db/init/schema.sql"));
        var match = Pattern.compile("(?s)CREATE TABLE IF NOT EXISTS `" + table + "` .*?\\) ENGINE").matcher(ddl);
        assertThat(match.find()).as("DDL for %s", table).isTrue();
        config.addMapper(Class.forName("com.locallife.coupon.mapper." + mapper));
        var session = new SqlSessionFactoryBuilder().build(config).openSession();
        session.getConnection().createStatement().execute(match.group().replace(" ENGINE", ""));
        return session;
    }

    @ParameterizedTest
    @CsvSource({"1,1,2", "3,1,0", "4,0,3", "0,0,3", "-1,0,3"})
    void conditionalDeductionKeepsTheOtherBucketAndCannotResetQuota(int count, int rows, long left)
            throws Exception {
        try (var session = open("coupon_stock_bucket", "SeckillBucketMapper")) {
            var mapper = session.getMapper(SeckillBucketMapper.class);
            assertThat(mapper.available(42L, 1)).isNull();
            mapper.init(42L, 0, 10);
            mapper.init(42L, 1, 3);
            assertThat(mapper.deduct(42L, 1, count)).isEqualTo(rows);
            mapper.init(42L, 1, 300);
            assertThat(mapper.available(42L, 1)).isEqualTo(left);
            assertThat(mapper.issued(42L, 1)).isEqualTo(3L - left);
            assertThat(mapper.available(42L, 0)).isEqualTo(10L);
        }
    }
}
