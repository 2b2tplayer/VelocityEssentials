package suiyuan.lanyu.mod.net;

import suiyuan.lanyu.mod.LanyuMod;
import suiyuan.lanyu.mod.platform.Platform;
import suiyuan.lanyu.mod.scan.NativeCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * 每设备 P-256（secp256r1）密钥对。
 *
 * <p>1.1.0 起登录不再依赖「客户端和代理共享一把静态密钥」，而是每台设备自己生成密钥对：
 * 代理只保存公钥并绑定 HWID，登录时校验设备签名。这样即使某一版内置的注册密钥泄露，
 * 也无法冒用其它已登记设备的身份；某台设备出问题可以单独撤销登记。
 *
 * <p>私钥存放位置由打包版本决定：
 * <ul>
 *   <li><b>native 版</b>：由反作弊核心 DLL 生成并用 DPAPI（当前 Windows 用户 + 本机）加密保存，
 *       Java 侧拿不到私钥字节，只能通过 DLL 请求签名；</li>
 *   <li><b>纯 Java 版</b>：私钥与公钥成对存在游戏目录 {@code lanyu/config/device.key}（仅非 Windows 使用）。</li>
 * </ul>
 *
 * <p>线上格式：公钥 X||Y 共 128 hex；签名 r||s 共 128 hex（对 {@code nonce|hwid|version} 的 SHA-256）。
 */
public final class DeviceKey {

    private static final Object LOCK = new Object();
    private static volatile KeyPair pair;
    private static volatile boolean failed;

    private DeviceKey() {
    }

    /** 设备公钥（X||Y，128 hex）；不可用返回空串 */
    public static String publicKeyHex() {
        String nativePub = NativeCore.devicePublicKey();
        if (!nativePub.isEmpty()) {
            return nativePub;
        }
        KeyPair keys = loadOrCreate();
        if (keys == null) {
            return "";
        }
        try {
            ECPublicKey publicKey = (ECPublicKey) keys.getPublic();
            ECPoint point = publicKey.getW();
            byte[] out = new byte[64];
            copyFixed(point.getAffineX().toByteArray(), out, 0);
            copyFixed(point.getAffineY().toByteArray(), out, 32);
            return hex(out);
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("设备公钥编码失败：{}", e.getMessage());
            return "";
        }
    }

    /** 对 {@code nonce|hwid|version} 做 ECDSA 签名（r||s，128 hex）；不可用返回空串 */
    public static String signHex(String nonce, String hwid, String version) {
        // native 核心可用时必须用核心里的同一把私钥签名：
        // 一旦回落到 Java 密钥，公钥来自 DLL、签名来自 Java，服务端必然校验失败
        if (!NativeCore.devicePublicKey().isEmpty()) {
            String nativeSig = NativeCore.deviceSign(nonce, hwid, version);
            if (nativeSig.isEmpty()) {
                LanyuMod.LOGGER.warn("native 设备签名失败，请重启游戏后再试");
            }
            return nativeSig;
        }
        KeyPair keys = loadOrCreate();
        if (keys == null) {
            return "";
        }
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(keys.getPrivate());
            signature.update((nullToEmpty(nonce) + "|" + nullToEmpty(hwid) + "|"
                    + nullToEmpty(version)).getBytes(StandardCharsets.UTF_8));
            return hex(derToRaw(signature.sign()));
        } catch (Throwable e) {
            LanyuMod.LOGGER.warn("设备签名失败：{}", e.getMessage());
            return "";
        }
    }

    // ------------------------------------------------------------------ 纯 Java 私钥

    private static KeyPair loadOrCreate() {
        if (pair != null) {
            return pair;
        }
        if (failed) {
            return null;
        }
        synchronized (LOCK) {
            if (pair != null) {
                return pair;
            }
            try {
                Path directory = Platform.gameDir().resolve("lanyu").resolve("config");
                Files.createDirectories(directory);
                Path file = directory.resolve("device.key");
                KeyFactory factory = KeyFactory.getInstance("EC");

                KeyPair loaded = read(factory, file);
                if (loaded != null) {
                    pair = loaded;
                    return pair;
                }
                if (Files.exists(file)) {
                    LanyuMod.LOGGER.warn("设备密钥文件无法解析，将生成新的密钥对");
                }
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
                generator.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair generated = generator.generateKeyPair();
                String content = "priv:" + Base64.getEncoder()
                        .encodeToString(generated.getPrivate().getEncoded())
                        + "\npub:" + Base64.getEncoder()
                        .encodeToString(generated.getPublic().getEncoded()) + "\n";
                Files.writeString(file, content, StandardCharsets.US_ASCII);
                pair = generated;
                return pair;
            } catch (Throwable e) {
                LanyuMod.LOGGER.warn("设备密钥初始化失败：{}", e.getMessage());
                failed = true;
                return null;
            }
        }
    }

    /** 读取 {@code priv:/pub:} 两行；文件不存在或格式不对返回 null */
    private static KeyPair read(KeyFactory factory, Path file) {
        if (!Files.exists(file)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.US_ASCII);
            String privateText = null;
            String publicText = null;
            for (String line : lines) {
                if (line.startsWith("priv:")) {
                    privateText = line.substring(5).trim();
                } else if (line.startsWith("pub:")) {
                    publicText = line.substring(4).trim();
                }
            }
            if (privateText == null || publicText == null) {
                return null;
            }
            PrivateKey privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(
                    Base64.getDecoder().decode(privateText)));
            PublicKey publicKey = factory.generatePublic(new X509EncodedKeySpec(
                    Base64.getDecoder().decode(publicText)));
            return new KeyPair(publicKey, privateKey);
        } catch (Throwable e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 编码工具

    /** 大整数字节（可能带符号位 0x00）→ 定长 32 字节，右侧补/左侧截断 */
    private static void copyFixed(byte[] value, byte[] out, int offset) {
        int start = 0;
        while (start < value.length - 1 && value[start] == 0) {
            start++;
        }
        int length = value.length - start;
        if (length > 32) {
            start += length - 32;
            length = 32;
        }
        System.arraycopy(value, start, out, offset + (32 - length), length);
    }

    /** JCA 的 DER 签名 → 定长 r||s（各 32 字节） */
    private static byte[] derToRaw(byte[] der) {
        // 30 <len> 02 <rLen> <r> 02 <sLen> <s>
        int index;
        if ((der[1] & 0x80) == 0) {
            index = 2;
        } else {
            index = 2 + (der[1] & 0x7F);
        }
        index++;                                  // INTEGER 标记
        int rLength = der[index++] & 0xFF;
        byte[] r = Arrays.copyOfRange(der, index, index + rLength);
        index += rLength;
        index++;                                  // INTEGER 标记
        int sLength = der[index++] & 0xFF;
        byte[] s = Arrays.copyOfRange(der, index, index + sLength);
        byte[] out = new byte[64];
        copyFixed(r, out, 0);
        copyFixed(s, out, 32);
        return out;
    }

    private static String hex(byte[] data) {
        StringBuilder builder = new StringBuilder(data.length * 2);
        for (byte value : data) {
            builder.append(Character.forDigit((value >> 4) & 0xF, 16));
            builder.append(Character.forDigit(value & 0xF, 16));
        }
        return builder.toString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
