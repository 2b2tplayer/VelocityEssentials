package suiyuan.lanyu.mod.net;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

/**
 * 纯 Java 版的签名实现（native 版打包时会排除本类）。
 *
 * <p>由 {@code native/build/gen_auth_key.py} 根据 {@code keys/auth.key} 生成，勿手改。
 * 密钥必须与代理插件 {@code com.bladehonor.ve.hwid.ModAuth} 完全一致。
 */
public final class JavaAuthKey {

    private static final byte[] E = {
            (byte) 0x59, (byte) 0x6C, (byte) 0xEA, (byte) 0x25, (byte) 0xFD, (byte) 0xBF, (byte) 0xFC, (byte) 0x61, (byte) 0xDF, (byte) 0x52, (byte) 0xCE, (byte) 0x52, (byte) 0x64, (byte) 0xCF, (byte) 0xD4, (byte) 0x4C,
            (byte) 0x2B, (byte) 0x6E, (byte) 0x02, (byte) 0xD5, (byte) 0xE0, (byte) 0x28, (byte) 0x51, (byte) 0x1C, (byte) 0x1E, (byte) 0x26, (byte) 0x2F, (byte) 0x31, (byte) 0x6C, (byte) 0x62, (byte) 0x80, (byte) 0x08,
            (byte) 0xEE, (byte) 0xED, (byte) 0x8F, (byte) 0x91, (byte) 0x44, (byte) 0x91, (byte) 0x3F, (byte) 0xF2, (byte) 0x03, (byte) 0x3C, (byte) 0x44, (byte) 0x70, (byte) 0x87, (byte) 0xB1, (byte) 0xE4, (byte) 0x80,
            (byte) 0x60, (byte) 0x30, (byte) 0x89, (byte) 0xE5, (byte) 0x5E, (byte) 0x58, (byte) 0x69, (byte) 0xC1, (byte) 0x78, (byte) 0x3D, (byte) 0xF7, (byte) 0x41, (byte) 0x50, (byte) 0x67, (byte) 0xCA, (byte) 0x9F,
            (byte) 0xC0, (byte) 0xEF, (byte) 0xFC, (byte) 0x6E, (byte) 0x41, (byte) 0xD5, (byte) 0x8A, (byte) 0x5E, (byte) 0xB1, (byte) 0x13, (byte) 0xE3, (byte) 0xEC, (byte) 0x63, (byte) 0x96, (byte) 0x76, (byte) 0x2D,
            (byte) 0x69, (byte) 0x6D, (byte) 0x3C, (byte) 0x97, (byte) 0x7E, (byte) 0xC1, (byte) 0xD1, (byte) 0x2C, (byte) 0x3C, (byte) 0x5B, (byte) 0xDF, (byte) 0x75, (byte) 0x7A, (byte) 0xCE, (byte) 0x85, (byte) 0x50,
            (byte) 0x2F, (byte) 0xF8, (byte) 0xF0, (byte) 0x7D, (byte) 0xE8, (byte) 0x4D, (byte) 0xB1, (byte) 0x80, (byte) 0x4F, (byte) 0x1D, (byte) 0xDD, (byte) 0xE0, (byte) 0x2A, (byte) 0x04, (byte) 0xB5, (byte) 0x6C,
            (byte) 0x12, (byte) 0x2F, (byte) 0xDC, (byte) 0x74, (byte) 0x6A, (byte) 0x9A, (byte) 0x91, (byte) 0xA7, (byte) 0x21, (byte) 0xB7, (byte) 0x2B, (byte) 0xB7, (byte) 0x34, (byte) 0xF2, (byte) 0xD1, (byte) 0x50
    };

    private JavaAuthKey() {
    }

    private static byte[] key() {
        byte[] key = new byte[32];
        for (int i = 0; i < 32; i++) {
            int a = E[i * 4] & 0xFF;
            int b = E[i * 4 + 1] & 0xFF;
            int c = E[i * 4 + 2] & 0xFF;
            int d = E[i * 4 + 3] & 0xFF;
            key[i] = (byte) (((a * b + c) & 0xFF) ^ d);
        }
        return key;
    }

    /** nonce|hwid|version 的 HMAC-SHA256（小写十六进制），异常时返回空串 */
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
