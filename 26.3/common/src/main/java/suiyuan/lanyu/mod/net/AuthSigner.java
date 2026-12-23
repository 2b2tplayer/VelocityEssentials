package suiyuan.lanyu.mod.net;

import suiyuan.lanyu.mod.scan.NativeCore;

/**
 * 模组专用验证通道的签名入口。
 *
 * <p>代理连上后会下发一段随机数（挑战），客户端必须用内置密钥算出一个
 * HMAC-SHA256 才能被认定为"真的装了模组"。这样别人就算用自定义客户端
 * 往 {@code velocityessentials:hwid} 里塞伪造报文，也拿不到正确的签名 ——
 * 代理会一直认为他没装模组。
 *
 * <p>密钥放在哪由打包版本决定：
 * <ul>
 *   <li><b>native 版</b>：密钥只存在于反作弊核心 DLL 里（{@link NativeCore#sign}），
 *       Java 侧没有密钥，反编译 jar 也拿不到；DLL 在签名前还会用自己读到的
 *       MachineGuid 复核 hwid，改包伪造的 HWID 会被直接拒绝；</li>
 *   <li><b>纯 Java 版</b>：DLL 不随包分发，回落到 {@link JavaAuthKey} 里的内置密钥
 *       （这个类在 native 版打包时会被排除）。</li>
 * </ul>
 */
public final class AuthSigner {

    private AuthSigner() {
    }

    /** nonce|hwid|version 的 HMAC-SHA256（小写十六进制），失败返回空串 */
    public static String sign(String nonce, String hwid, String version) {
        String nativeMac = NativeCore.sign(nonce, hwid, version);
        if (!nativeMac.isEmpty()) {
            return nativeMac;
        }
        // native 版把 JavaAuthKey 从 jar 里排除了，这里会抛 NoClassDefFoundError；
        // 捕获后返回空串，代理侧按"验证失败"处理（不会误判成通过）
        try {
            return JavaAuthKey.sign(nonce, hwid, version);
        } catch (Throwable e) {
            return "";
        }
    }

    /** 1.1.0 起：每设备公钥（X||Y，128 hex），失败返回空串 */
    public static String devicePubKey() {
        return DeviceKey.publicKeyHex();
    }

    /** 1.1.0 起：每设备 ECDSA 签名（r||s，128 hex），失败返回空串 */
    public static String deviceSign(String nonce, String hwid, String version) {
        return DeviceKey.signHex(nonce, hwid, version);
    }
}

