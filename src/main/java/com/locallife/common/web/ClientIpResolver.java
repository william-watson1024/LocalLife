package com.locallife.common.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 解析真实客户端 IP。
 * <p>
 * 规则：
 * 1. 只有请求来自可信代理（{@code app.trusted-proxies}，默认仅环回）时才读取
 *    {@code X-Forwarded-For} / {@code X-Real-IP}；直连请求一律用 {@code remoteAddr}，
 *    否则调用方自己写一个头就能换 IP 绕过限流。
 * 2. {@code X-Forwarded-For} 是「代理逐跳追加」的头，最左边是客户端可自由填写的内容，
 *    因此必须从右往左回溯，跳过可信代理后取第一个不可信地址。
 * 3. 头里的每一段都必须是合法 IP 字面量，出现非法片段则整段头都不采信（回落到 remoteAddr）；
 *    头过长或跳数过多同样不采信。
 * <p>
 * 返回值一定是一个合法 IP 字符串（解析不出 remoteAddr 时是 {@code unknown}），
 * 因为它会直接拼进 Redis key，不能让任意字符串混进去。
 */
@Component
public class ClientIpResolver {

    /** 头过长或多于该跳数时整段忽略：伪造的长头不该消耗我们的解析成本。 */
    private static final int MAX_HEADER_LENGTH = 1024;
    private static final int MAX_HOPS = 16;

    /** remoteAddr 缺失时的兜底值，只能出现在不正常的容器实现里。 */
    private static final String FALLBACK_IP = "unknown";

    private final List<IpRange> trusted;

    public ClientIpResolver(@Value("${app.trusted-proxies:127.0.0.0/8,::1}") String trustedProxies) {
        this.trusted = IpRange.parseAll(trustedProxies);
    }

    /** 解析出本次请求应归属的客户端 IP。 */
    public String resolve(HttpServletRequest request) {
        Ip remote = Ip.parse(request.getRemoteAddr());
        if (remote == null) return FALLBACK_IP;
        if (!isTrusted(remote)) return remote.text();
        for (Ip hop : forwardedHops(request)) {
            if (!isTrusted(hop)) return hop.text();
        }
        // 整条链都是可信代理（或没有头）：说明客户端就是直连的那个代理。
        return remote.text();
    }

    private boolean isTrusted(Ip ip) {
        for (IpRange range : trusted) {
            if (range.matches(ip.bytes())) return true;
        }
        return false;
    }

    /**
     * 从右往左（最近的代理 → 客户端）返回可信链路上的地址。
     * 任何一段不是合法 IP，或头超出长度/跳数上限，都返回空列表表示整段不采信。
     */
    private List<Ip> forwardedHops(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return parseForwardedChain(forwarded);
        }
        return parseRealIp(request.getHeader("X-Real-IP"));
    }

    /** {@code X-Forwarded-For} 存在就以它为准；超长或跳数过多时整条链都不采信。 */
    private static List<Ip> parseForwardedChain(String forwarded) {
        if (forwarded.length() > MAX_HEADER_LENGTH) return List.of();
        String[] parts = forwarded.split(",");
        if (parts.length > MAX_HOPS) return List.of();
        return reversedHops(parts);
    }

    /** 代理逐跳追加，从最右边（最近一跳）往回读；任何一段非法就整段作废。 */
    private static List<Ip> reversedHops(String[] parts) {
        List<Ip> hops = new ArrayList<>(parts.length);
        for (int i = parts.length - 1; i >= 0; i--) {
            Ip hop = Ip.parse(parts[i]);
            if (hop == null) return List.of();
            hops.add(hop);
        }
        return hops;
    }

    /** 没有 {@code X-Forwarded-For} 时才看 {@code X-Real-IP}，同样只接受合法 IP 字面量。 */
    private static List<Ip> parseRealIp(String realIp) {
        if (realIp == null || realIp.isBlank() || realIp.length() > MAX_HEADER_LENGTH) {
            return List.of();
        }
        Ip hop = Ip.parse(realIp);
        if (hop == null) return List.of();
        return List.of(hop);
    }

    /** 已校验的 IP 字面量：文本用于 Redis key，字节用于网段匹配。 */
    private record Ip(String text, byte[] bytes) {

        static Ip parse(String raw) {
            if (raw == null) return null;
            String value = raw.trim();
            if (value.startsWith("[") && value.endsWith("]")) {
                value = value.substring(1, value.length() - 1);
            }
            if (value.isEmpty() || value.length() > 64 || !looksLikeLiteral(value)) return null;
            try {
                byte[] normalized = unmap(InetAddress.getByName(value).getAddress());
                return new Ip(InetAddress.getByAddress(normalized).getHostAddress(), normalized);
            } catch (UnknownHostException e) {
                return null;
            }
        }

        /**
         * 只放行 IP 字面量，域名/主机名一律拒绝。
         * 这一步必须在 {@link InetAddress#getByName} 之前：否则报文里写个域名就能触发 DNS 查询。
         * 顺带挡住 Java 对 "1" 这类简写地址的宽松解析。
         */
        private static boolean looksLikeLiteral(String value) {
            if (value.indexOf(':') >= 0) return value.matches("[0-9a-fA-F:.]+");
            return value.matches("\\d{1,3}(\\.\\d{1,3}){3}");
        }

        /** ::ffff:a.b.c.d 归一成 IPv4，让 IPv4 网段也能匹配上。 */
        private static byte[] unmap(byte[] bytes) {
            if (bytes.length != 16) return bytes;
            for (int i = 0; i < 10; i++) {
                if (bytes[i] != 0) return bytes;
            }
            if ((bytes[10] & 0xFF) != 0xFF || (bytes[11] & 0xFF) != 0xFF) return bytes;
            return Arrays.copyOfRange(bytes, 12, 16);
        }
    }

    /** 一个 CIDR 网段；IPv4 与 IPv6 地址族不同，一律不匹配。 */
    private record IpRange(byte[] network, int prefix) {

        boolean matches(byte[] address) {
            if (address.length != network.length) return false;
            int fullBytes = prefix / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (address[i] != network[i]) return false;
            }
            int restBits = prefix % 8;
            if (restBits == 0) return true;
            int mask = (0xFF << (8 - restBits)) & 0xFF;
            return (address[fullBytes] & mask) == (network[fullBytes] & mask);
        }

        /** 解析逗号分隔的网段列表；写错的条目直接跳过，不影响其他条目。 */
        static List<IpRange> parseAll(String spec) {
            List<IpRange> ranges = new ArrayList<>();
            if (spec == null) return ranges;
            for (String item : spec.split(",")) {
                IpRange range = parseRange(item);
                if (range != null) ranges.add(range);
            }
            return ranges;
        }

        /** 解析单个 CIDR 条目；空条目、非法 IP、非法前缀长度都返回 {@code null}。 */
        private static IpRange parseRange(String item) {
            String value = item.trim();
            if (value.isEmpty()) return null;
            int slash = value.lastIndexOf('/');
            Ip ip = Ip.parse(slash < 0 ? value : value.substring(0, slash));
            if (ip == null) return null;
            int maxPrefix = ip.bytes().length * 8;
            int bits = slash < 0 ? maxPrefix : parsePrefix(value, slash, maxPrefix);
            return bits < 0 ? null : new IpRange(ip.bytes(), bits);
        }

        /** 解析 {@code /} 后面的前缀长度；不是十进制数或超出地址族位宽返回 -1。 */
        private static int parsePrefix(String value, int slash, int maxPrefix) {
            try {
                int bits = Integer.parseInt(value.substring(slash + 1).trim());
                return bits < 0 || bits > maxPrefix ? -1 : bits;
            } catch (NumberFormatException e) {
                return -1;
            }
        }
    }
}
