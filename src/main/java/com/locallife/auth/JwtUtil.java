package com.locallife.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * 两套身份共用一把签名密钥，靠 claim {@code type} 区分。
 * <p>
 * 旧 token 没有 {@code type}（上线时只有 C 端用户），一律当 user 处理，不能让它失效。
 * 商户 token 带 {@code type=merchant}，{@link #parse} 直接拒绝，
 * 这样商户 token 进不了 C 端接口；反过来 {@link #parseMerchant} 也只认商户 token。
 */
@Component
public class JwtUtil {

    private static final String CLAIM_TYPE = "type";
    private static final String TYPE_USER = "user";
    private static final String TYPE_MERCHANT = "merchant";
    private static final String CLAIM_PHONE = "phone";
    private static final String CLAIM_MERCHANT_ID = "merchantId";

    private final SecretKey key;
    private final long expireMillis;

    public JwtUtil(@Value("${jwt.secret}") String secret,
                   @Value("${jwt.expire-minutes:720}") long minutes) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expireMillis = minutes * 60L * 1000L;
    }

    public String generate(Long userId, String phone) {
        return build(String.valueOf(userId), phone, TYPE_USER, null);
    }

    public String generateMerchant(Long staffId, Long merchantId, String phone) {
        return build(String.valueOf(staffId), phone, TYPE_MERCHANT, merchantId);
    }

    public LoginUser parse(String token) {
        Claims c = claims(token);
        if (TYPE_MERCHANT.equals(c.get(CLAIM_TYPE, String.class))) {
            // 商户和用户是两套身份，不能互相借道
            throw new IllegalArgumentException("merchant token cannot access user api");
        }
        return new LoginUser(Long.valueOf(c.getSubject()), c.get(CLAIM_PHONE, String.class));
    }

    public MerchantLogin parseMerchant(String token) {
        Claims c = claims(token);
        // 旧 token 没有 type，同样会落在这里被拒
        if (!TYPE_MERCHANT.equals(c.get(CLAIM_TYPE, String.class))) {
            throw new IllegalArgumentException("not a merchant token");
        }
        Object merchantId = c.get(CLAIM_MERCHANT_ID);
        if (merchantId == null) {
            throw new IllegalArgumentException("merchantId missing");
        }
        // Jackson 反序列化出来可能是 Integer，直接 get(..., Long.class) 会抛类型转换异常
        return new MerchantLogin(Long.valueOf(c.getSubject()),
                Long.valueOf(merchantId.toString()),
                c.get(CLAIM_PHONE, String.class));
    }

    private String build(String subject, String phone, String type, Long merchantId) {
        Date now = new Date();
        var builder = Jwts.builder()
                .subject(subject)
                .claim(CLAIM_PHONE, phone)
                .claim(CLAIM_TYPE, type)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expireMillis));
        if (merchantId != null) {
            builder.claim(CLAIM_MERCHANT_ID, merchantId);
        }
        return builder.signWith(key).compact();
    }

    private Claims claims(String token) {
        return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
    }
}
