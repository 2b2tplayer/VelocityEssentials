package com.bladehonor.ve.tools.config;

import com.bladehonor.ve.tools.pack.config.PackConfig;
import org.spongepowered.configurate.CommentedConfigurationNode;

import java.io.IOException;
import java.nio.file.Path;

/**
 * {@code plugins/VelocityEssentials/config.yml} 中 VE 工具模块相关段落
 * （{@code pack-host}、{@code resource-packs}、{@code server-versions}）。
 */
public final class PluginConfig {

    private final PackConfig packHost;
    private final CommentedConfigurationNode root;

    private PluginConfig(PackConfig packHost, CommentedConfigurationNode root) {
        this.packHost = packHost;
        this.root = root;
    }

    public static PluginConfig load(Path dataDirectory) throws IOException {
        CommentedConfigurationNode root = ResourceFiles.loadYaml(dataDirectory.resolve("config.yml"));
        return new PluginConfig(PackConfig.from(root.node("pack-host")), root);
    }

    public PackConfig packHost() {
        return packHost;
    }

    /** 本次读取的 {@code resource-packs} 节点，避免重载时再次读文件。 */
    public CommentedConfigurationNode resourcePacks() {
        return root.node("resource-packs");
    }
}
