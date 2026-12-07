package com.locallife.auth;

import com.locallife.common.security.AdminLogin;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * 三套身份共用一把签名密钥，靠 claim {@code type} 区分：user（C 端）/ merchant（商户）/ admin（管理端）。
 * <p>
 * 旧 token 没有 {@code type}（上线时只有 C 端用户），一律当 user 处理，不能让它失效。
 * 商户、管理端 token 都带各自的 {@code type}，{@link #parse} 直接拒绝，
 * 这样它们进不了 C 端接口；反过来 {@link #parseMerchant} / {@link #parseAdmin} 也只认自己的 type。
 * <p>
 * 管理端是独立账号体系（admin_user），token 里只放 adminId + username，角色每次请求回库读取，
 * 因此调整角色/禁用账号对已签发的 token 立即生效。
 */
@Component
public class JwtUtil {

    private static final String CLAIM_TYPE = "type";
    private static final String TYPE_USER = "user";
    private static final String TYPE_MERCHANT = "merchant";
    private static final String TYPE_ADMIN = "admin";
    private static final String CLAIM_PHONE = "phone";
    private static final String CLAIM_MERCHANT_ID = "merchantId";
    private static final String CLAIM_USERNAME = "username";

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

    /** 管理端 token：subject=adminId，额外带 username；角色不进 token，避免角色变更后还要等 token 过期。 */
    public String generateAdmin(Long adminId, String username) {
        Date now = new Date();
        return Jwts.builder()
                .subject(String.valueOf(adminId))
                .claim(CLAIM_USERNAME, username)
                .claim(CLAIM_TYPE, TYPE_ADMIN)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expireMillis))
                .signWith(key)
                .compact();
    }

    public LoginUser parse(String token) {
        Claims c = claims(token);
        String type = c.get(CLAIM_TYPE, String.class);
        if (type != null && !TYPE_USER.equals(type)) {
            // 商户、管理端是独立身份，不能借 C 端 token 互相通行；旧 token 没有 type，仍按 user 处理
            throw new IllegalArgumentException("not a user token");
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

    public AdminLogin parseAdmin(String token) {
        Claims c = claims(token);
        if (!TYPE_ADMIN.equals(c.get(CLAIM_TYPE, String.class))) {
            // C 端 / 商户 token 一律拒绝，管理端只能从 /api/admin/auth/login 拿 token
            throw new IllegalArgumentException("not an admin token");
        }
        String username = c.get(CLAIM_USERNAME, String.class);
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username missing");
        }
        return new AdminLogin(Long.valueOf(c.getSubject()), username);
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
