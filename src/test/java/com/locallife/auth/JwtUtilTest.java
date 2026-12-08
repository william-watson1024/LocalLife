package com.locallife.auth;

import com.locallife.common.security.AdminLogin;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 三套身份共用一个密钥，靠 claim {@code type} 隔离。
 * <p>
 * 样例重点：C 端 token 不能进商户/管理端，旧 token（无 type）必须继续按 user 解析，
 * 否则上线当天所有已登录用户会被踢下线。
 */
class JwtUtilTest {

    private static final String SECRET =
            "unit-test-jwt-secret-0123456789abcdef0123456789abcdef";

    private final JwtUtil jwt = new JwtUtil(SECRET, 60);

    private static SecretKey key() {
        return Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
    }

    private static String unsignedClaims(String subject, String type) {
        Date now = new Date();
        var builder = Jwts.builder()
                .subject(subject)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + 60_000));
        if (type != null) {
            builder.claim("type", type);
        }
        return builder.signWith(key()).compact();
    }

    @Test
    void userTokenRoundTrip() {
        LoginUser user = jwt.parse(jwt.generate(42L, "13800000000"));
        assertEquals(42L, user.userId().longValue());
        assertEquals("13800000000", user.phone());
        assertThrows(IllegalArgumentException.class, () -> jwt.parseMerchant(jwt.generate(42L, "p")));
        assertThrows(IllegalArgumentException.class, () -> jwt.parseAdmin(jwt.generate(42L, "p")));
    }

    @Test
    void merchantTokenCarriesMerchantId() {
        String token = jwt.generateMerchant(7L, 9L, "13900000000");
        MerchantLogin login = jwt.parseMerchant(token);
        assertEquals(7L, login.staffId().longValue());
        assertEquals(9L, login.merchantId().longValue());
        assertEquals("13900000000", login.phone());
        assertThrows(IllegalArgumentException.class, () -> jwt.parse(token));
    }

    @Test
    void adminTokenCarriesUsernameOnly() {
        String token = jwt.generateAdmin(3L, "root");
        AdminLogin login = jwt.parseAdmin(token);
        assertEquals(3L, login.adminId().longValue());
        assertEquals("root", login.username());
        assertThrows(IllegalArgumentException.class, () -> jwt.parse(token));
    }

    @Test
    @DisplayName("旧 token 没有 type，仍按 C 端用户解析")
    void legacyTokenWithoutTypeStaysUserToken() {
        String legacy = unsignedClaims("99", null);
        assertEquals(99L, jwt.parse(legacy).userId().longValue());
        assertThrows(IllegalArgumentException.class, () -> jwt.parseMerchant(legacy));
        assertThrows(IllegalArgumentException.class, () -> jwt.parseAdmin(legacy));
    }

    @Test
    void expiredTokenRejected() {
        String token = new JwtUtil(SECRET, -1).generate(1L, "13800000000");
        assertThrows(ExpiredJwtException.class, () -> jwt.parse(token));
    }

    @Test
    void tokenFromAnotherSecretRejected() {
        String foreign = new JwtUtil("another-secret-0123456789abcdef0123456789abcdef", 60)
                .generate(1L, "13800000000");
        assertThrows(JwtException.class, () -> jwt.parse(foreign));
    }

    @Test
    @DisplayName("商户 token 少了 merchantId 不能放过")
    void merchantTokenMissingMerchantIdRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> jwt.parseMerchant(unsignedClaims("7", "merchant")));
    }

    @Test
    @DisplayName("管理端 token 少了 username 不能放过")
    void adminTokenMissingUsernameRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> jwt.parseAdmin(unsignedClaims("3", "admin")));
    }
}
