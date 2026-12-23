package com.bladehonor.ve.hwid;

import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本次代理会话有效的验证令牌。
 *
 * <p>设备验证通过后签发一个随机令牌给客户端，同一局游戏内掉线重连时可以直接带令牌，
 * 省掉重复挑战。令牌只存在代理内存里：代理一重启全部失效，不落库、不跨会话，
 * 也不作为长期凭据使用。
 */
public final class SessionToken {

    private record Entry(UUID uuid, String hwid) {
    }

    private final SecureRandom random = new SecureRandom();
    /** token → 绑定信息 */
    private final Map<String, Entry> tokens = new ConcurrentHashMap<>();

    /** 签发一个令牌（16 字节随机数的 hex） */
    public String issue(UUID uuid, String hwid) {
        byte[] raw = new byte[16];
        random.nextBytes(raw);
        StringBuilder token = new StringBuilder(32);
        for (byte b : raw) {
            token.append(Character.forDigit((b >> 4) & 0xF, 16));
            token.append(Character.forDigit(b & 0xF, 16));
        }
        String value = token.toString();
        tokens.put(value, new Entry(uuid, hwid == null ? "" : hwid));
        return value;
    }

    /** 校验令牌是否属于该玩家 + HWID */
    public boolean verify(UUID uuid, String hwid, String token) {
        if (uuid == null || token == null || token.isBlank()) {
            return false;
        }
        Entry entry = tokens.get(token);
        if (entry == null) {
            return false;
        }
        if (!uuid.equals(entry.uuid())) {
            return false;
        }
        String expected = hwid == null ? "" : hwid;
        return entry.hwid().equals(expected);
    }

    /** 玩家退出 / 换号时吊销 */
    public void revoke(UUID uuid) {
        tokens.values().removeIf(entry -> entry.uuid().equals(uuid));
    }

    /** 设备被封禁时吊销该 HWID 下所有令牌 */
    public void revokeHwid(String hwid) {
        if (hwid == null || hwid.isBlank()) {
            return;
        }
        tokens.values().removeIf(entry -> entry.hwid().equals(hwid));
    }
}
