package com.bladehonor.ve.hwid;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 模组专用验证通道的签名校验。
 *
 * <p>密钥必须与客户端模组 {@code suiyuan.lanyu.mod.net.AuthSigner} 完全一致；
 * 改一边就要同时改另一边，否则所有客户端都会被判成"伪造"。
 *
 * <p>加这一层的意义：{@code velocityessentials:hwid} 是明文自定义报文，任何自定义客户端
 * 或转发代理都能照着格式发一份假的（伪造账号、伪造 HWID、伪装成装了模组）。
 * 加了挑战应答之后，代理下发一次性随机数，客户端必须用内置密钥算出 HMAC 才算通过 ——
 * 没有密钥就装不过去，反过来也就能确认"这条连接确实是模组发出来的"。
 */
public final class ModAuth {

    private ModAuth() {
    }

    /** 构建期生成并持久化在 keys/auth.key 中的共享密钥 */
    private static byte[] key() {
        return AuthKey.key();
    }

    /** 校验客户端回传的签名（常量时间比较，避免时序侧信道） */
    public static boolean verify(String nonce, String hwid, String version, String mac) {
        if (mac == null || mac.isEmpty()) {
            return false;
        }
        String expected = sign(nonce, hwid, version);
        if (expected.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                mac.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    public static String sign(String nonce, String hwid, String version) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key(), "HmacSHA256"));
            String text = nullToEmpty(nonce) + "|" + nullToEmpty(hwid) + "|" + nullToEmpty(version);
            byte[] digest = mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}

