package suiyuan.lanyu.mod.scan;

import suiyuan.lanyu.mod.platform.Platform;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 客户端模组指纹采集：不只看模组 id / 名字 / 简介，而是读取实际 mods 目录里的 jar，
 * 采集 jar 哈希、条目索引哈希、元数据哈希、包名前缀以及类字节码里的高信号作弊字符串。
 *
 * <p>这里只采集并生成 fp* 标记，判定与封禁仍由代理 scan.yml 的 known-fingerprints / known-flags 决定。
 */
public final class FingerprintScanner {

    private static final int MAX_JARS = 24;
    private static final long MAX_JAR_BYTES = 160L * 1024 * 1024;
    private static final int MAX_CLASS_BYTES = 2 * 1024 * 1024;
    private static final int MAX_FLAGS_LENGTH = 15000;

    // 只保留高信号作弊词；fullbright / disabler 等通用词正常模组也会出现，已移除避免误判
    private static final String[] CHEAT_MARKERS = {
            "killaura", "autoclicker", "crystalaura", "bedaura", "antiknockback",
            "nofall", "scaffold", "aimbot", "triggerbot", "blockesp", "chestesp",
            "tracers", "fakeplayer", "waterwalk", "freecam"
    };

    private static final String[] SKIP_PACKAGE_PREFIXES = {
            "net/minecraft", "java/", "javax/", "org/lwjgl", "com/google",
            "org/apache", "kotlin", "net/fabricmc", "net/neoforged",
            "org/spongepowered", "com/mojang", "it/unimi", "org/slf4j",
            "org/jetbrains", "org/objectweb", "net/java", "io/netty"
    };

    private static volatile String cachedKey = "";
    private static volatile String cachedResult = "";

    private FingerprintScanner() {
    }

    /** 返回逗号分隔的 fp* 标记（结果按 mods 目录文件列表/大小/时间缓存） */
    public static String scan() {
        try {
            Path mods = Platform.gameDir().resolve("mods");
            if (mods == null || !Files.isDirectory(mods)) {
                return "";
            }
            List<Path> jars = new ArrayList<>();
            try (Stream<Path> stream = Files.list(mods)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                        .filter(path -> {
                            String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                            return !name.contains("lanyuservermods") && !name.contains("velocityessentials");
                        })
                        .sorted()
                        .limit(MAX_JARS)
                        .forEach(jars::add);
            }
            StringBuilder key = new StringBuilder();
            for (Path jar : jars) {
                try {
                    key.append(jar.getFileName()).append('|')
                            .append(Files.size(jar)).append('|')
                            .append(Files.getLastModifiedTime(jar).toMillis()).append(';');
                } catch (Throwable ignored) {
                    key.append(jar.getFileName()).append(";");
                }
            }
            String keyText = key.toString();
            if (keyText.equals(cachedKey)) {
                return cachedResult;
            }
            Set<String> tokens = new LinkedHashSet<>();
            for (Path jar : jars) {
                scanJar(jar, tokens);
            }
            String result = joinLimited(tokens);
            cachedKey = keyText;
            cachedResult = result;
            return result;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void scanJar(Path jar, Set<String> tokens) {
        try {
            long size = Files.size(jar);
            if (size <= 0 || size > MAX_JAR_BYTES) {
                return;
            }
            String jarHash = sha256Hex(Files.newInputStream(jar));
            tokens.add("fpjar:" + jarHash.substring(0, 16));
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                List<String> names = new ArrayList<>();
                java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (!entry.isDirectory()) {
                        names.add(entry.getName());
                    }
                }
                Collections.sort(names);
                StringBuilder index = new StringBuilder();
                for (String name : names) {
                    index.append(name).append('\n');
                }
                String idxHash = sha256Hex(index.toString().getBytes(StandardCharsets.UTF_8));
                tokens.add("fpidx:" + idxHash.substring(0, 16));

                // 元数据哈希：兼容 Fabric / NeoForge 常见声明文件
                for (String metaName : new String[]{
                        "fabric.mod.json", "META-INF/neoforge.mods.toml", "META-INF/mods.toml"
                }) {
                    ZipEntry meta = zip.getEntry(metaName);
                    if (meta == null || meta.getSize() > 128 * 1024) {
                        continue;
                    }
                    try (InputStream in = zip.getInputStream(meta)) {
                        String text = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                                .replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
                        String metaHash = sha256Hex(text.getBytes(StandardCharsets.UTF_8));
                        tokens.add("fpmeta:" + metaHash.substring(0, 16));
                    }
                    break;
                }

                Map<String, Integer> packageCounts = new HashMap<>();
                Set<String> foundMarkers = new LinkedHashSet<>();
                for (String name : names) {
                    if (name.endsWith(".class")) {
                        String className = name.substring(0, name.length() - 6);
                        int slash = className.lastIndexOf('/');
                        if (slash > 0) {
                            String pkg = className.substring(0, slash);
                            String[] parts = pkg.split("/");
                            String root = parts.length >= 2 ? parts[0] + "/" + parts[1] : pkg;
                            root = root.toLowerCase(Locale.ROOT);
                            if (!root.isEmpty() && !isSkippedPackage(root)) {
                                packageCounts.merge(root, 1, Integer::sum);
                            }
                        }
                    }
                }
                List<Map.Entry<String, Integer>> ranked = new ArrayList<>(packageCounts.entrySet());
                ranked.removeIf(e -> e.getValue() < 2);
                ranked.sort((a, b) -> b.getValue() - a.getValue());
                for (int i = 0; i < Math.min(2, ranked.size()); i++) {
                    tokens.add("fppkg:" + ranked.get(i).getKey());
                }

                // 类字节码字符串特征：扫描常量池/类名中的高信号作弊模块单词
                for (String name : names) {
                    if (!name.endsWith(".class")) {
                        continue;
                    }
                    ZipEntry entry = zip.getEntry(name);
                    if (entry == null || entry.getSize() > MAX_CLASS_BYTES) {
                        continue;
                    }
                    try (InputStream in = zip.getInputStream(entry)) {
                        byte[] data = in.readAllBytes();
                        String text = new String(data, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
                        for (String marker : CHEAT_MARKERS) {
                            if (text.contains(marker)) {
                                foundMarkers.add(marker);
                            }
                        }
                    } catch (Throwable ignored) {
                        // 单个类读取失败不影响其他指纹
                    }
                    if (foundMarkers.size() == CHEAT_MARKERS.length) {
                        break;
                    }
                }
                for (String marker : foundMarkers) {
                    tokens.add("fpstr:" + marker);
                }
            }
        } catch (Throwable ignored) {
            // jar 损坏/被占用时忽略该文件
        }
    }

    private static boolean isSkippedPackage(String root) {
        for (String prefix : SKIP_PACKAGE_PREFIXES) {
            if (root.equals(prefix) || root.startsWith(prefix + "/") || (prefix.endsWith("/") && root.startsWith(prefix))) {
                return true;
            }
        }
        return false;
    }

    private static String joinLimited(Set<String> tokens) {
        StringBuilder out = new StringBuilder();
        for (String token : tokens) {
            if (out.length() + token.length() + 1 > MAX_FLAGS_LENGTH) {
                break;
            }
            if (out.length() > 0) {
                out.append(',');
            }
            out.append(token);
        }
        return out.toString();
    }

    private static String sha256Hex(InputStream in) throws Exception {
        try (InputStream stream = in) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int len;
            while ((len = stream.read(buf)) != -1) {
                digest.update(buf, 0, len);
            }
            return hex(digest.digest());
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return hex(digest.digest(data));
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
