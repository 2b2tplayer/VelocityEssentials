package io.github.polang233.velocitytoolbox;

import com.bladehonor.ve.config.VEConfig;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import io.github.polang233.velocitytoolbox.command.ModuleStatus;
import io.github.polang233.velocitytoolbox.command.VelocityToolboxCommand;
import io.github.polang233.velocitytoolbox.config.PluginConfig;
import io.github.polang233.velocitytoolbox.lang.Lang;
import io.github.polang233.velocitytoolbox.pack.config.PackConfig;
import io.github.polang233.velocitytoolbox.pack.config.PackRules;
import io.github.polang233.velocitytoolbox.pack.delivery.PackSender;
import io.github.polang233.velocitytoolbox.pack.host.PackService;
import io.github.polang233.velocitytoolbox.plugins.PluginLoadService;
import io.github.polang233.velocitytoolbox.version.ServerVersionService;
import org.slf4j.Logger;

import java.nio.file.Path;

/**
 * VelocityToolbox 的运行时模块（已并入 VelocityEssentials）。
 *
 * <p>原插件是独立的 Velocity 插件；并入后不再注册自己的插件与命令，
 * 而是由 {@code VelocityEssentials} 在启动时创建本类，并把命令树挂到 {@code /ve} 下：
 * {@code /ve pack ...}、{@code /ve plugin ...}。
 *
 * <p>配置使用 {@code plugins/VelocityEssentials/config.yml}，
 * 文案直接读取 VelocityEssentials 的 messages_&lt;lang&gt;.yml，不再维护独立的 lang 目录。
 *
 * <p>各模块默认关闭（与上游 VelocityToolbox 一致）；插件热加载属于高风险功能，
 * 开启前请确认可以接受热卸载不彻底导致的问题。
 */
public final class VelocityToolboxPlugin {

    private final Object owner;
    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final String version;
    private final Lang lang;

    private PackService packService;
    private PackSender packSender;
    private PluginLoadService pluginLoadService;
    private ServerVersionService serverVersionService;
    private ModuleStatus moduleStatus;
    private CommandDispatcher<CommandSource> dispatcher;
    private volatile boolean packError;

    public VelocityToolboxPlugin(Object owner, ProxyServer proxy, Logger logger,
                                 Path dataDirectory, VEConfig config, String version) {
        this.owner = owner;
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
        this.version = version;
        this.lang = new Lang(config);
    }

    public String version() {
        return version;
    }

    public void start() {
        packService = new PackService(dataDirectory, proxy.getConsoleCommandSource(), lang);
        packSender = new PackSender(owner, proxy, packService, lang, logger);
        reloadConfig();

        pluginLoadService = new PluginLoadService(proxy, logger, lang, dataDirectory);
        serverVersionService = new ServerVersionService(owner, proxy, dataDirectory, lang, logger);
        serverVersionService.start();
        moduleStatus = new ModuleStatus(proxy, lang, pluginLoadService, packService, packSender);

        VelocityToolboxCommand toolboxCommand = new VelocityToolboxCommand(
                this, proxy, pluginLoadService, packService, lang, packSender);
        BrigadierCommand command = toolboxCommand.build();
        dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(command.getNode());

        lang.send(proxy.getConsoleCommandSource(), "main.log.started",
                Lang.ph("version", version()));
    }

    /** 把 {@code /ve <module> ...} 的参数拼成 Toolbox 命令树能识别的输入并执行 */
    public void execute(CommandSource source, String module, String[] args) {
        if (dispatcher == null) {
            return;
        }
        // /ve pack help 等价于 /ve pack（各模块不带参数时就是帮助）
        if (args.length == 1 && args[0].equalsIgnoreCase("help")) {
            args = new String[0];
        }
        String line = "vtoolbox " + module + (args.length == 0 ? "" : " " + String.join(" ", args));
        try {
            dispatcher.execute(line, source);
        } catch (CommandSyntaxException e) {
            lang.send(source, "common.usage", Lang.ph("usage", "/ve " + module));
        } catch (RuntimeException e) {
            logger.warn("执行 /ve {} 失败：{}", module, e.toString());
            lang.send(source, "common.usage", Lang.ph("usage", "/ve " + module));
        }
    }

    /**
     * {@code /ve reload} 与 {@code /ve pack} 相关重载都走这里：
     * 重载配置、资源包托管和子服版本限制，不重载其它插件。
     */
    public synchronized boolean reloadAll() {
        boolean success = reloadConfig();
        try {
            serverVersionService.reload();
        } catch (Exception exception) {
            logger.error(lang.plain("server.versions.log.reload-failed"), exception);
            success = false;
        }
        return success;
    }

    public void showStatus(CommandSource source, boolean details) {
        if (moduleStatus != null) {
            moduleStatus.show(source, serverVersionService.status(details), packError, details);
        }
    }

    public void stop() {
        if (packSender != null) packSender.close();
        if (packService != null) packService.close();
        if (serverVersionService != null) serverVersionService.close();
    }

    /** 读取一次 config.yml 并应用资源包；失败时保留已生效的部分。 */
    private boolean reloadConfig() {
        try {
            PluginConfig config = PluginConfig.load(dataDirectory);
            PackConfig host = config.packHost();
            for (String warning : host.warnings()) logger.warn(warning);
            PackService.Prepared prepared = packService.prepare(host);
            PackRules rules = PackRules.read(config.resourcePacks(), prepared.list(), prepared.directory(),
                    host.enabled(), logger::warn);
            packService.apply(prepared);
            packSender.apply(rules);
            packError = false;
            return true;
        } catch (Exception exception) {
            packError = true;
            logger.error(lang.plain("main.log.reload-failed"), exception);
            return false;
        }
    }
}
