package com.locallife.coupon.seckill;

import com.locallife.coupon.mapper.SeckillBucketMapper;
import com.locallife.coupon.mapper.SeckillTransferMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeckillTransferLedgerTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void replaysNeverDoubleMoveOrCancelCommittedQuota(int source) throws Exception {
        try (var db = open()) {
            var buckets = db.getMapper(SeckillBucketMapper.class);
            var ledger = ledger(db);
            var t = new SeckillTransfer("move", 42, source, 7, "PREPARED");
            buckets.init(42, source, 20);
            buckets.deduct(42, source, 13);
            buckets.init(42, t.target(), 0);
            ledger.prepare(t);
            ledger.prepare(t);
            assertThat(ledger.pending(source, 1)).containsExactly(t);
            assertThat(ledger.active(42)).isTrue();
            assertThat(ledger.debit(t)).isTrue();
            assertThat(ledger.debit(t)).isTrue();
            assertThat(ledger.cancel(t)).isFalse();
            assertThat(buckets.available(42, source)).isZero();
            ledger.finish(t);
            var sent = ledger.find("move", source);
            assertThat(sent.status()).isEqualTo("DEBITED");
            ledger.credit(sent);
            ledger.credit(sent);
            assertThat(buckets.available(42, t.target())).isEqualTo(7);
            ledger.credited(sent);
            assertThat(ledger.find("move", source).status()).isEqualTo("CREDITED");
            ledger.finish(sent);
            assertThat(ledger.active(42)).isFalse();
            assertThat(ledger.pending(source, 1)).isEmpty();
        }
    }
    @Test
    void duplicateTransferCannotAppendSecondOutboxEntry() throws Exception {
        try (var db = SeckillBucketMapperTest.open("coupon_stock_transfer", "SeckillTransferMapper");
             var stmt = db.getConnection().createStatement()) {
            String insert = "INSERT IGNORE INTO coupon_stock_transfer " +
                    "(transfer_id, template_id, bucket_id, amount, status) VALUES ('a',42,0,7,'PREPARED')";
            assertThat(stmt.executeUpdate(insert)).isOne();
            assertThat(stmt.executeUpdate(insert)).isZero();
        }
    }

    @Test
    void insufficientSourceAndCancellationProtectAgainstLateDebit() throws Exception {
        try (var db = open()) {
            var buckets = db.getMapper(SeckillBucketMapper.class);
            var ledger = ledger(db);
            buckets.init(42, 0, 6);
            var t = new SeckillTransfer("a", 42, 0, 7, "PREPARED");
            ledger.prepare(t);
            assertThat(ledger.debit(t)).isFalse();
            assertThat(ledger.cancel(t)).isTrue();
            assertThat(ledger.cancel(t)).isTrue();
            assertThat(ledger.debit(t)).isFalse();
            assertThat(buckets.available(42, 0)).isEqualTo(6);
            assertThat(ledger.active(42)).isTrue();
            ledger.finish(t);
            assertThat(ledger.active(42)).isFalse();
        }
    }

    @Test
    void reusedIdWithDifferentAmountAndInvalidRequestsAreRejected() throws Exception {
        try (var db = open()) {
            var ledger = ledger(db);
            var t = new SeckillTransfer("a", 42, 0, 2, "PREPARED");
            ledger.prepare(t);
            assertThatThrownBy(() -> ledger.prepare(new SeckillTransfer("a", 42, 0, 3, "PREPARED")))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> ledger.credit(t)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> ledger.prepare(new SeckillTransfer("b", 42, 0, 0, "PREPARED")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void smallScanWindowDoesNotStarveLaterTransfers() throws Exception {
        try (var db = open()) {
            var ledger = ledger(db);
            ledger.prepare(new SeckillTransfer("a", 42, 0, 1, "PREPARED"));
            ledger.prepare(new SeckillTransfer("b", 42, 0, 1, "PREPARED"));
            var first = ledger.pending(0, 1);
            db.commit();
            assertThat(ledger.pending(0, 1)).hasSize(1).doesNotContainAnyElementsOf(first);
        }
    }

    private static SeckillTransferLedger ledger(SqlSession db) {
        return new SeckillTransferLedger(db.getMapper(SeckillTransferMapper.class));
    }

    private static SqlSession open() throws Exception {
        var db = SeckillBucketMapperTest.open("coupon_stock_transfer", "SeckillTransferMapper");
        db.getConfiguration().addMapper(SeckillBucketMapper.class);
        var match = Pattern.compile("(?s)CREATE TABLE IF NOT EXISTS `coupon_stock_bucket` .*?\\) ENGINE")
                .matcher(Files.readString(Path.of("db/init/schema.sql")));
        assertThat(match.find()).isTrue();
        db.getConnection().createStatement().execute(match.group().replace(" ENGINE", ""));
        return db;
    }
}
