package com.bladehonor.ve.hwid;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;

/**
 * 每设备 P-256（secp256r1）签名校验。
 *
 * <p>线上格式统一为定长 hex：
 * <ul>
 *   <li>公钥：X||Y 各 32 字节，共 128 字符；</li>
 *   <li>签名：r||s 各 32 字节，共 128 字符（JCA 的 {@code SHA256withECDSA} 用 DER，这里做转换）。</li>
 * </ul>
 *
 * <p>被签名的内容是 {@code nonce|hwid|version} 的 SHA-256。
 */
public final class DeviceAuth {

    /** P-256 公钥/签名原始字节长度 */
    private static final int COMPONENT = 32;

    private DeviceAuth() {
    }

    /** 校验签名；任何格式问题都返回 false */
    public static boolean verify(String pubkeyHex, String data, String sigHex) {
        if (pubkeyHex == null || sigHex == null || data == null) {
            return false;
        }
        byte[] pubkey = decodeHex(pubkeyHex);
        byte[] rawSig = decodeHex(sigHex);
        if (pubkey == null || pubkey.length != COMPONENT * 2) {
            return false;
        }
        if (rawSig == null || rawSig.length != COMPONENT * 2) {
            return false;
        }
        try {
            BigInteger x = new BigInteger(1, Arrays.copyOfRange(pubkey, 0, COMPONENT));
            BigInteger y = new BigInteger(1, Arrays.copyOfRange(pubkey, COMPONENT, COMPONENT * 2));
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            ECParameterSpec spec = parameters.getParameterSpec(ECParameterSpec.class);
            PublicKey key = KeyFactory.getInstance("EC")
                    .generatePublic(new ECPublicKeySpec(new ECPoint(x, y), spec));

            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initVerify(key);
            signature.update(data.getBytes(StandardCharsets.UTF_8));
            return signature.verify(rawToDer(rawSig));
        } catch (Exception e) {
            return false;
        }
    }

    /** r||s（各 32 字节）→ ASN.1 DER 的 SEQUENCE{INTEGER r, INTEGER s} */
    static byte[] rawToDer(byte[] raw) {
        byte[] r = derInteger(Arrays.copyOfRange(raw, 0, COMPONENT));
        byte[] s = derInteger(Arrays.copyOfRange(raw, COMPONENT, COMPONENT * 2));
        int length = r.length + s.length;
        byte[] out;
        if (length < 128) {
            out = new byte[2 + length];
            out[0] = 0x30;
            out[1] = (byte) length;
            System.arraycopy(r, 0, out, 2, r.length);
            System.arraycopy(s, 0, out, 2 + r.length, s.length);
        } else {
            // 两个 INTEGER 最长 35+35=70，实际不会走到这里，仍按长格式写全
            out = new byte[3 + length];
            out[0] = 0x30;
            out[1] = (byte) 0x81;
            out[2] = (byte) length;
            System.arraycopy(r, 0, out, 3, r.length);
            System.arraycopy(s, 0, out, 3 + r.length, s.length);
        }
        return out;
    }

    private static byte[] derInteger(byte[] value) {
        int start = 0;
        while (start < value.length - 1 && value[start] == 0) {
            start++;
        }
        byte[] trimmed = Arrays.copyOfRange(value, start, value.length);
        // 最高位为 1 时需要补一个 0x00，避免被当成负数
        boolean pad = (trimmed[0] & 0x80) != 0;
        int length = trimmed.length + (pad ? 1 : 0);
        byte[] out = new byte[2 + length];
        out[0] = 0x02;
        out[1] = (byte) length;
        System.arraycopy(trimmed, 0, out, 2 + (pad ? 1 : 0), trimmed.length);
        return out;
    }

    /** 严格 hex 解码：长度为奇数或含非 hex 字符返回 null */
    static byte[] decodeHex(String text) {
        if (text == null) {
            return null;
        }
        String value = text.trim();
        if (value.isEmpty() || (value.length() & 1) != 0) {
            return null;
        }
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int high = Character.digit(value.charAt(i * 2), 16);
            int low = Character.digit(value.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) {
                return null;
            }
            out[i] = (byte) ((high << 4) | low);
        }
        return out;
    }
}
