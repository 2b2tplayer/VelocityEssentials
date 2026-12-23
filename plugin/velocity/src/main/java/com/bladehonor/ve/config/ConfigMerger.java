package com.bladehonor.ve.config;

import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 jar 内<b>默认配置里新增的键</b>自动补进磁盘上那份旧配置文件。
 *
 * <p><b>要解决的问题</b>：插件升级后默认资源多了新的配置项（例如 {@code stats.online-source}），
 * 但服主手上那份 config.yml 还是上个版本 —— 这些项读不到，服主也根本不知道有它们可用。
 * 消息文件同理：新版本新增的消息键在旧文件里缺失，{@code getMessage()} 只能把键名本身
 * 当成文案发给玩家。
 *
 * <p><b>原则：只增不改。</b>已有键的值、顺序、注释全部原样保留，绝不删除或重写任何一行；
 * 服主自己加的额外键也不会被动。合并前会先把原文件备份成 {@code *.bak}。
 *
 * <p><b>做法</b>：按缩进扫描默认文件与磁盘文件，得到「键路径 → 该键所在的行块 + 父块结束位置」；
 * 磁盘里缺失的键，就把默认文件里那段原始文本（<b>含其上方紧邻的注释</b>）插入到磁盘文件
 * 父块的末尾；顶层键缺失则直接追加到文件末尾。缺失键的父块也缺失时，以父块整块插入，
 * 不再单独处理其子键。
 */
final class ConfigMerger {

    /**
     * 读取 UTF-8 文本并去掉文件头的 BOM（可能连续多个）。
     *
     * <p>用记事本 / PowerShell 另存的中文配置会带 U+FEFF，SnakeYAML 会直接报
     * "found character '\uFEFF' that cannot start any token" 并整体加载失败，
     * 表现为该模块配置"凭空消失"（典型后果：数据库配置读不到，所有持久化退化成内存，
     * 重启后数据全没了）。所有 YAML 读取都走这里。
     */
    static String readUtf8(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        int start = 0;
        while (start < text.length() && text.charAt(start) == '\uFEFF') {
            start++;
        }
        return start == 0 ? text : text.substring(start);
    }

    /**
     * 不参与自动补全的顶层键。默认文件里这些节写的只是"示例"，真实内容由服主自己维护，
     * 把示例插进别人的配置里只会造成混乱。
     */
    private static final Set<String> USER_DATA_SECTIONS =
            Set.of("modes", "go-servers", "hubs", "kick-blacklist");

    private final Logger logger;

    ConfigMerger(Logger logger) {
        this.logger = logger;
    }

    /** 一个键在文件中的位置：路径、缩进、以及它那段原始文本的行范围 */
    private static final class Block {

        final List<String> path;
        final int indent;
        /** 该键原始文本的起始行（已跳过起始空行，含上方紧邻注释） */
        final int rawStart;
        /** 键所在行；原始文本至少保留到这一行 */
        final int keyLine;
        /** 原始文本的结束行（不含）。出栈时确定 */
        int rawEnd;
        /** 第一个子键的缩进；没有子键时为 -1 */
        int childIndent = -1;

        Block(List<String> path, int indent, int rawStart, int keyLine) {
            this.path = path;
            this.indent = indent;
            this.rawStart = rawStart;
            this.keyLine = keyLine;
            this.rawEnd = keyLine + 1;
        }
    }

    /** 一行解析出的键：缩进 + 键名 */
    private record KeyLine(int indent, String name) {
    }

    /** 一次待执行的插入：插入位置 + 内容 */
    private record Insert(int position, List<String> lines) {
    }

    /**
     * 把默认资源里磁盘文件缺失的键补进磁盘文件；无缺失时不写盘。
     *
     * @param diskFile 磁盘上的配置文件
     * @param resource jar 内对应的默认资源名
     * @return 本次补充的键路径；空列表表示没有任何变更
     */
    List<String> merge(Path diskFile, String resource) {
        List<String> defaults = readResource(resource);
        if (defaults.isEmpty()) {
            return List.of();
        }

        List<String> disk;
        try {
            disk = new ArrayList<>(Files.readAllLines(diskFile, StandardCharsets.UTF_8));
            // 记事本 / PowerShell 另存会带 UTF-8 BOM（U+FEFF），YAML 解析会直接失败。
            // 这里顺手把文件头的 BOM 去掉，补全后写回干净的文本。
            while (!disk.isEmpty() && !disk.get(0).isEmpty() && disk.get(0).charAt(0) == '\uFEFF') {
                disk.set(0, disk.get(0).substring(1));
            }
        } catch (IOException e) {
            logger.warn("读取 {} 失败，跳过配置补全: {}", diskFile.getFileName(), e.getMessage());
            return List.of();
        }

        List<Block> defaultBlocks = scan(defaults);
        List<Block> diskBlocks = scan(disk);

        Set<String> diskPaths = new LinkedHashSet<>();
        Map<String, Block> diskByPath = new LinkedHashMap<>();
        for (Block block : diskBlocks) {
            diskPaths.add(pathKey(block.path));
            diskByPath.put(pathKey(block.path), block);
        }
        // 顶层键的父路径 "" 指向文件末尾
        diskByPath.putIfAbsent("", new Block(List.of(), -1, disk.size(), disk.size()));

        // 按文档顺序（父键一定排在子键之前）挑出缺失的键，逐块插入
        Map<String, List<List<String>>> pending = new LinkedHashMap<>();
        Set<String> alreadyInserted = new LinkedHashSet<>();
        List<String> added = new ArrayList<>();

        for (Block block : defaultBlocks) {
            String path = pathKey(block.path);
            String parent = pathKey(block.path.subList(0, block.path.size() - 1));

            if (alreadyInserted.contains(parent)) {
                continue;                     // 父块整块补进去了，子键跟着一起进来
            }
            if (diskPaths.contains(path)) {
                continue;                     // 磁盘上已有
            }
            if (USER_DATA_SECTIONS.contains(block.path.get(0))) {
                continue;                     // 用户数据节及其子键，一律不补
            }

            Block diskParent = diskByPath.get(parent);
            if (diskParent == null) {
                continue;                     // 父键在磁盘上也不存在，交给更高层的块整块插入
            }

            int targetIndent;
            if (diskParent.indent < 0) {
                targetIndent = rootIndent(diskBlocks);       // 顶层键：对齐磁盘上已有的顶层缩进
            } else if (diskParent.childIndent >= 0) {
                targetIndent = diskParent.childIndent;
            } else {
                targetIndent = diskParent.indent + 2;        // 父块还没有任何子键
            }
            List<String> blockLines = reindent(blockText(defaults, block), block.indent, targetIndent);
            // 插到文件/块末尾时，与上一块之间补一个空行，避免粘在一起
            if (diskParent.indent < 0 && !onesAlreadyBlank(disk, diskParent.rawEnd)) {
                blockLines = prependBlank(blockLines);
            }

            pending.computeIfAbsent(parent, k -> new ArrayList<>()).add(blockLines);
            alreadyInserted.add(path);
            added.add(path);
        }

        if (added.isEmpty()) {
            return List.of();
        }

        // 汇总插入点：同一个父块的多个缺失键合成一次插入，保持默认文件里的原始顺序
        List<Insert> inserts = new ArrayList<>();
        for (Map.Entry<String, List<List<String>>> entry : pending.entrySet()) {
            Block diskParent = diskByPath.get(entry.getKey());
            List<String> merged = new ArrayList<>();
            for (List<String> part : entry.getValue()) {
                merged.addAll(part);
            }
            inserts.add(new Insert(diskParent.rawEnd, merged));
        }
        // 从后往前插，前面的插入不会影响后面的行号
        inserts.sort((a, b) -> Integer.compare(b.position(), a.position()));

        List<String> result = new ArrayList<>(disk);
        for (Insert insert : inserts) {
            int pos = Math.min(insert.position(), result.size());
            result.addAll(pos, insert.lines());
        }

        writeBack(diskFile, result);
        return added;
    }

    /** 写回磁盘：先备份为 *.bak，再整文件覆盖 */
    private void writeBack(Path diskFile, List<String> lines) {
        Path backup = diskFile.resolveSibling(diskFile.getFileName() + ".bak");
        try {
            Files.copy(diskFile, backup, StandardCopyOption.REPLACE_EXISTING);
            Files.write(diskFile, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.error("回写 {} 失败（改动未生效，请手动从 {} 恢复或对照默认文件补充）: {}",
                    diskFile.getFileName(), backup.getFileName(), e.getMessage());
        }
    }

    /** 读取 jar 内默认资源的所有行；不存在时返回空列表 */
    private List<String> readResource(String resource) {
        try (InputStream in = ConfigMerger.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                logger.warn("jar 内缺少默认资源: {}", resource);
                return List.of();
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException e) {
            logger.warn("读取默认资源 {} 失败，跳过配置补全: {}", resource, e.getMessage());
            return List.of();
        }
    }

    /** 取某个键的原始文本（含上方紧邻注释），并去掉尾部多余的空白/注释行 */
    private List<String> blockText(List<String> lines, Block block) {
        int end = Math.min(block.rawEnd, lines.size());
        while (end > block.keyLine + 1 && isBlankOrComment(lines.get(end - 1))) {
            end--;
        }
        return new ArrayList<>(lines.subList(block.rawStart, end));
    }

    /** 按目标缩进整体平移一个文本块；空行保持为空 */
    private List<String> reindent(List<String> lines, int from, int to) {
        int delta = to - from;
        if (delta == 0) {
            return lines;
        }
        List<String> out = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line.isBlank()) {
                out.add("");
            } else if (delta > 0) {
                out.add(" ".repeat(delta) + line);
            } else {
                int strip = Math.min(-delta, leadingSpaces(line));
                out.add(line.substring(strip));
            }
        }
        return out;
    }

    /**
     * 磁盘文件里顶层键的缩进。正常写法都是 0，但保留这个探测是为了兼容
     * 手工调整过缩进（例如整份文件统一缩进 1 格）的配置，避免补进去的键层次错位。
     */
    private int rootIndent(List<Block> diskBlocks) {
        for (Block block : diskBlocks) {
            if (block.path.size() == 1) {
                return block.indent;
            }
        }
        return 0;
    }

    private List<String> prependBlank(List<String> lines) {
        List<String> out = new ArrayList<>(lines.size() + 1);
        out.add("");
        out.addAll(lines);
        return out;
    }

    /** 位置前面那一行是否已经是空行（判断要不要补空行做分隔） */
    private boolean onesAlreadyBlank(List<String> lines, int position) {
        int prev = position - 1;
        return prev < 0 || prev >= lines.size() || lines.get(prev).isBlank();
    }

    private int leadingSpaces(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return i;
    }

    private boolean isBlankOrComment(String line) {
        String trimmed = line.trim();
        return trimmed.isEmpty() || trimmed.startsWith("#");
    }

    /**
     * 按缩进扫描整个文件，返回全部键块，<b>按行号升序（父键在子键之前）</b>排列。
     */
    private List<Block> scan(List<String> lines) {
        List<Block> blocks = new ArrayList<>();
        Deque<Block> stack = new ArrayDeque<>();

        // 连续的空行/注释行：其起点既属于上一个块的结尾，也可能作为下一个键的说明
        int pendingStart = -1;       // 含空行
        int pendingContent = -1;     // 跳过起始空行后的第一条注释

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();

            if (trimmed.isEmpty()) {
                if (pendingStart < 0) {
                    pendingStart = i;
                }
                // 空行会打断"紧贴键的说明注释"：它上面的注释属于上一节（往往是收尾说明），
                // 不能当成下面这个键的说明，否则会把上一节的注释搬到新键前面去
                pendingContent = -1;
                continue;
            }
            if (trimmed.startsWith("#")) {
                if (pendingStart < 0) {
                    pendingStart = i;
                }
                if (pendingContent < 0) {
                    pendingContent = i;
                }
                continue;
            }

            KeyLine key = parseKeyLine(line);
            if (key == null) {
                pendingStart = -1;       // 列表项等续行，不参与键树
                pendingContent = -1;
                continue;
            }

            int rawStart = pendingContent >= 0 ? pendingContent : i;
            int blockEnd = pendingStart >= 0 ? pendingStart : i;
            pendingStart = -1;
            pendingContent = -1;

            // 缩进 >= 当前键的块到此结束
            while (!stack.isEmpty() && stack.peek().indent >= key.indent) {
                stack.pop().rawEnd = blockEnd;
            }
            if (!stack.isEmpty()) {
                stack.peek().childIndent = key.indent;
            }

            List<String> parentPath = stack.isEmpty()
                    ? List.of()
                    : stack.peek().path;
            List<String> path = new ArrayList<>(parentPath);
            path.add(key.name);

            Block block = new Block(path, key.indent, rawStart, i);
            stack.push(block);
            blocks.add(block);
        }

        int end = lines.size();
        while (!stack.isEmpty()) {
            stack.pop().rawEnd = end;
        }
        blocks.sort((a, b) -> Integer.compare(a.keyLine, b.keyLine));
        return blocks;
    }

    /**
     * 把一行解析成「缩进 + 键名」；不是键行（空行、注释、列表项等）返回 null。
     */
    private KeyLine parseKeyLine(String line) {
        int indent = leadingSpaces(line);
        String rest = line.substring(indent);
        if (rest.isEmpty() || rest.charAt(0) == '#' || rest.charAt(0) == '-') {
            return null;
        }
        int colon = rest.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String name = rest.substring(0, colon).trim();
        return name.isEmpty() ? null : new KeyLine(indent, name);
    }

    /** 键路径转成一个可比较的字符串 */
    private String pathKey(List<String> path) {
        return String.join(".", path);
    }
}
