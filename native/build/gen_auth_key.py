# 构建期生成公开版专用 HMAC 密钥。
#
# - 密钥文件在仓库根目录 keys/auth.key，五个版本共用一份；
#   不存在时（第一次编译）生成 32 字节随机密钥并持久化，之后每次构建复用，不会覆盖；
# - 由密钥确定性地生成 128 字节拆分表 E，保证同一密钥每次生成的代码完全一致；
# - 同时写入 native 头文件、代理插件 AuthKey.java、模组纯 Java 版 JavaAuthKey.java。
#
# 用法（在模组工程根目录）：python native/build/gen_auth_key.py [版本目录...]
# 不传版本目录时默认写入全部五个版本的 JavaAuthKey.java。
import os
import random
import secrets
import sys

NATIVE_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
MODS_ROOT = os.path.abspath(os.path.join(NATIVE_ROOT, ".."))
KEY_FILE = os.path.abspath(os.path.join(MODS_ROOT, "keys", "auth.key"))
HEADER_FILE = os.path.join(NATIVE_ROOT, "build", "auth_key.h")
PLUGIN_KEY_FILE = os.path.join(
    MODS_ROOT, "plugin", "velocity", "src", "main", "java",
    "com", "bladehonor", "ve", "hwid", "AuthKey.java")
DEFAULT_VERSION_DIRS = ["1.21.11", "26.1", "26.2", "26.3", "26.4"]


def load_key():
    if os.path.isfile(KEY_FILE):
        with open(KEY_FILE, "r", encoding="utf-8") as handle:
            text = handle.read().strip()
        try:
            key = bytes.fromhex(text)
        except ValueError as error:
            raise SystemExit("keys/auth.key 不是合法的十六进制：" + str(error))
        if len(key) != 32:
            raise SystemExit("keys/auth.key 必须是 32 字节（64 位十六进制）")
        return key
    key = secrets.token_bytes(32)
    os.makedirs(os.path.dirname(KEY_FILE), exist_ok=True)
    with open(KEY_FILE, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(key.hex() + "\n")
    print("已生成新密钥：" + KEY_FILE)
    return key


def encode(key):
    """把 32 字节密钥拆成 128 字节表：K = ((A * B + C) & 0xFF) ^ D。"""
    rng = random.Random(key)
    table = []
    for value in key:
        a = rng.randrange(1, 256)
        b = rng.randrange(1, 256)
        d = rng.randrange(0, 256)
        c = ((value ^ d) - ((a * b) & 0xFF)) & 0xFF
        table.extend((a, b, c, d))
    return table


def hex_body(values, indent="        ", cast=False):
    pattern = "(byte) 0x%02X" if cast else "0x%02X"
    lines = []
    for index in range(0, len(values), 16):
        chunk = ", ".join(pattern % value for value in values[index:index + 16])
        lines.append(indent + chunk)
    return ",\n".join(lines)


def write_header(table):
    os.makedirs(os.path.dirname(HEADER_FILE), exist_ok=True)
    text = (
        "// 自动生成（native/build/gen_auth_key.py），勿手改。\n"
        "#pragma once\n"
        "namespace lanyu_key {\n"
        "static const unsigned char KEY_ENC[128] = {\n"
        + hex_body(table) +
        "};\n"
        "}\n"
    )
    with open(HEADER_FILE, "w", encoding="utf-8", newline="\r\n") as handle:
        handle.write(text)


def write_plugin_key(table):
    text = """package com.bladehonor.ve.hwid;

/**
 * 构建期生成的 HMAC 密钥（与客户端模组、纯 Java 版共用）。
 *
 * <p>由 {@code native/build/gen_auth_key.py} 根据 {@code keys/auth.key} 生成，勿手改。
 */
final class AuthKey {

    private static final byte[] E = {
%s
    };

    private AuthKey() {
    }

    static byte[] key() {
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
}
""" % hex_body(table, "            ", True)
    write_text(PLUGIN_KEY_FILE, text)


def write_mod_key(table, version_dir):
    target = os.path.join(
        version_dir, "common", "src", "main", "java",
        "suiyuan", "lanyu", "mod", "net", "JavaAuthKey.java")
    text = """package suiyuan.lanyu.mod.net;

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
%s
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
""" % hex_body(table, "            ", True)
    write_text(target, text)
    return target


def write_text(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(text)


def main():
    key = load_key()
    table = encode(key)
    write_header(table)
    write_plugin_key(table)
    if len(sys.argv) > 1:
        version_dirs = [os.path.abspath(arg) for arg in sys.argv[1:]]
    else:
        version_dirs = [os.path.join(MODS_ROOT, v) for v in DEFAULT_VERSION_DIRS]
    print("密钥指纹：" + key.hex())
    print("已生成：" + HEADER_FILE)
    print("已生成：" + PLUGIN_KEY_FILE)
    for version_dir in version_dirs:
        print("已生成：" + write_mod_key(table, version_dir))


if __name__ == "__main__":
    main()
