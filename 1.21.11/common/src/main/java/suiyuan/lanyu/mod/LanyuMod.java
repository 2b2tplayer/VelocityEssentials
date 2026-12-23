package suiyuan.lanyu.mod;

import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 所有加载器共享的模组常量与基础设施。
 *
 * <p>真正的平台相关代码（网络注册、客户端事件）在各加载器模块的入口里，
 * 这里只管 id / 日志这些与加载器无关的东西。
 */
public final class LanyuMod {

    public static final String MOD_ID = "velocityessentials";

    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private LanyuMod() {
    }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}

