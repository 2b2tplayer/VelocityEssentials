# VelocityEssentials 客户端模组（公开版）

Fabric / NeoForge 双端，与服务端 `VelocityEssentials` 代理插件配套使用。
公开版产物不做混淆：模组 jar 与 native DLL 均原样打包。

## 支持的版本

| 目标版本 | Minecraft | NeoForge | Fabric API | JDK |
|---|---|---|---|---|
| `1.21.11` | 1.21.11 | 21.11.42 | 0.141.6+1.21.11 | 21（仅 1.21.11 的工具链） |
| `26.1` | 26.1.2 | 26.1.2.71 | 0.145.4+26.1.2 | 25 |
| `26.2` | 26.2 | 26.2.0.57 | 0.161.0+26.2 | 25 |
| `26.3` | 26.3 | 26.3.0.76 | 0.153.1+26.3 | 25 |
| `26.4` | 26.4 | 26.4.1.5-beta | 0.161.1+26.4 | 25 |

加载器一律取可用的最低正式版本（26.4 的 NeoForge 目前只有 beta）。

## 目录结构

```
VelocityEssentials-mods/
  gradlew(.bat)        唯一构建入口
  settings.gradle.kts  五个版本作为 included build
  build.gradle.kts     版本任务（dist12111 / dist261 ...）
  1.21.11/  26.1/  26.2/  26.3/  26.4/
      common/ fabric/ neoforge/   模组本体
      native/                     反作弊核心源码（明文，不做混淆）
      dist/                       构建产物
  plugin/                         Velocity 主插件 + Paper 桥接插件（五个版本共用；成品 jar 放在此处）
  keys/auth.key                   HMAC 密钥（五个版本共用一份，首次编译自动生成，之后沿用）
```

各版本依赖的 Minecraft / NeoForge / Fabric API 完全不同，所以仓库里仍是五个独立构建，
由根目录的 composite build 统一驱动；**一个 Gradle、一个入口**。

## 构建

```powershell
.\gradlew.bat dist12111    # 只构建 1.21.11
.\gradlew.bat dist261      # 只构建 26.1
.\gradlew.bat dist262      # 只构建 26.2
.\gradlew.bat dist263      # 只构建 26.3
.\gradlew.bat dist264      # 只构建 26.4
.\gradlew.bat distAll      # 五个版本全做
.\gradlew.bat versions     # 查看版本与命令对照
```

每个版本内部的流水线：

1. 生成/复用 HMAC 密钥：仓库根目录的 `keys/auth.key` 五个版本共用，不存在时（第一次编译）
   才随机生成 32 字节并落盘，之后每次构建发现文件存在就直接沿用，不会覆盖；再据此生成
   `native/build/auth_key.h`、插件 `plugin/.../AuthKey.java` 与模组 `JavaAuthKey.java`
2. 编译 native 反作弊核心 `wutil_x64.dll`（MSVC）
3. 把刚编译出的 DLL 原样复制到 `common` 资源（公开版**不加密、不混淆**，运行时直接释放到游戏目录 `lanyu/dll/`）
4. 编译 Fabric / NeoForge 模组（`native` 版 + `purejava` 版）
5. 编译 Velocity 主插件与 Paper 桥接插件，成品 jar 放到根目录 `plugin/`
6. 4 个模组 jar 复制到该版本的 `dist/`（插件不放进 dist/）

公开版不做 jar 混淆，`dist/` 里的模组 jar 就是编译产物本身。

## dist 产物（每个版本 4 个模组 jar）

| 文件 | 说明 |
|---|---|
| `velocityessentials-<版本>-fabric-native.jar` | Fabric + 反作弊核心 |
| `velocityessentials-<版本>-fabric-purejava.jar` | Fabric 纯 Java 版 |
| `velocityessentials-<版本>-neoforge-native.jar` | NeoForge + 反作弊核心 |
| `velocityessentials-<版本>-neoforge-purejava.jar` | NeoForge 纯 Java 版 |

## 插件产物（根目录 `plugin/`）

| 文件 | 说明 |
|---|---|
| `VelocityEssentials-1.0.0.jar` | Velocity 主插件 |
| `VelocityEssentialsBridge-1.0.0.jar` | Paper 桥接插件 |

## 按平台选包

| 平台 | 安装包 | 检测方式 |
|---|---|---|
| Windows PC | `*-native.jar` | 反作弊核心 DLL + 纯 Java 采集 |
| Android（PojavLauncher / Fold Craft 等）、Linux、macOS | `*-purejava.jar` | 纯 Java 采集（无 DLL） |

- 非 Windows 误装 `native` 包不会报错，会跳过 DLL 并写日志
- **Windows 上装 `purejava` 会被服务端踢出**（提示“请使用 Windows 版本模组”），防止删掉 DLL 绕过检测
- 装错加载器（Fabric 包放进 NeoForge）只会不加载，不会误判

## 功能

- 全服喊话 / 邀请 / 公告的屏幕跑马灯
- PvP HUD、计分板层、HUD 位置编辑器
- 替换原版暂停菜单与客户端设置界面
- 窗口标题与图标（1.21.11/26.2 及以前走 GLFW，26.3 起原版换成 SDL3，代码同步改成 SDL 接口）
- 更新日志面板、设备信息采集同意窗口
- 设备指纹（HWID）与环境快照上报
- 首次设备登记（HMAC）与每设备 P-256 签名，替代旧版 `server_tag`

配置：`lanyu/config/velocityessentials-hud.json`（1.21.11）；26.1–26.4 沿用 `lanyu/config/lanyuservermods-hud.json`（删除后按默认值重建）。
资源包目录：`lanyu/resourcepacks/`（重定向原版 resourcepacks，放在这里的材质包启动时不会被删除）。

## 客户端认证

公开版不使用 `server_tag`。鉴权分两层：首次连接时客户端用构建期写入的 32 字节 HMAC 密钥对
`nonce|hwid|version` 签名，代理用同一把密钥校验；之后客户端为每台设备生成 P-256 密钥对，
公钥登记到代理，后续用私钥签名，代理只保存/校验公钥。

- HMAC 密钥来自仓库根目录 `keys/auth.key`（五个版本共用一份），首次构建自动生成，之后一直复用
- 构建脚本会把同一把密钥写入 native 头文件、插件 `AuthKey.java` 与模组 `JavaAuthKey.java`
- 更换密钥等于让现有客户端全部认证失败，**请备份 `keys/auth.key`**

## 安全说明

- 模组与代理之间用构建期生成的 HMAC 密钥 + 每设备 P-256 签名认证（密钥来源见上）
- 公开版 native 不做混淆：`obf_strings.h` 直接存明文字符串，DLL 编译后原样打入模组资源，
  不加密、不压缩
- DLL 只负责采集（模块、进程、hook、调试器、设备码），判定规则在服务端 `scan.yml`
- DLL 运行时释放到游戏目录 `lanyu/dll/`，不写入系统目录
