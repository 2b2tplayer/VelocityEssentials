<p align="center">
  <img src="plugin/icon.png" alt="VelocityEssentials" width="128">
</p>

# VelocityEssentials

一套跨服一体化方案，包含三个部分：

| 组件 | 位置 | 作用 |
|---|---|---|
| 代理插件 | `VelocityEssentials-mods/plugin/velocity/` | 匹配 `/pp`、回大厅 `/hub`、组队、举报、维护、MOTD、封禁重定向、客户端安全检测、运维工具箱 |
| 子服桥接 | `VelocityEssentials-mods/plugin/paper/` | 箱子界面、处罚执行、PlaceholderAPI 变量，与代理通过 `velocityessentials:*` 通道通信 |
| 客户端模组 | `VelocityEssentials-mods/`（`1.21.11/` … `26.4/` 各含 `common` / `fabric` / `neoforge`） | 全服消息跑马灯、HUD、暂停菜单、设备指纹与环境上报 |

版本：插件的 `1.0.0`，客户端模组 `1.2.0`　运行环境：Velocity 4.x / Paper 1.20+ / Minecraft 1.21.11 及 26.1–26.4 / Java 21+（26.x 需 Java 25）

> 公开版产物原样打包：模组 jar 与 native DLL 均直接输出。

---

## 目录

- [一、项目结构](#一项目结构)
- [二、部署](#二部署)
  - [2.1 代理](#21-代理)
  - [2.2 子服](#22-子服)
  - [2.3 客户端](#23-客户端)
- [三、配置文件](#三配置文件)
- [四、指令](#四指令)
  - [4.1 玩家指令](#41-玩家指令)
  - [4.2 管理员指令](#42-管理员指令)
  - [4.3 组队指令](#43-组队指令)
  - [4.4 好友指令](#44-好友指令)
  - [4.5 社交指令](#45-社交指令)
  - [4.6 维护指令](#46-维护指令)
  - [4.7 子服桥接指令](#47-子服桥接指令)
  - [4.8 VE 工具模块（运维工具箱）](#48-ve-工具模块运维工具箱)
- [五、权限节点](#五权限节点)
- [六、匹配与分流](#六匹配与分流)
- [七、客户端安全](#七客户端安全)
  - [7.1 模组检测](#71-模组检测)
  - [7.2 注入检测](#72-注入检测)
  - [7.3 客户端认证](#73-客户端认证)
  - [7.4 设备指纹与反伪装](#74-设备指纹与反伪装)
  - [7.5 纯 Java 包限制](#75-纯-java-包只在非-windows-使用)
- [八、数据库](#八数据库)
- [九、PlaceholderAPI 变量](#九placeholderapi-变量)
  - [9.1 人数变量](#91-人数变量)
  - [9.2 封禁变量](#92-封禁变量)
- [十、消息与本地化](#十消息与本地化)
- [十一、客户端模组](#十一客户端模组)
  - [11.1 功能](#111-功能)
  - [11.2 按平台选包](#112-按平台选包)
- [十二、常见问题](#十二常见问题)
- [十三、构建](#十三构建)
  - [13.1 前置条件](#131-前置条件)
  - [13.2 一键构建](#132-一键构建)
  - [13.3 单独编译](#133-单独编译)
  - [13.4 产物](#134-产物)
- [十四、认证判定：公开 API（BindProvider）](#十四认证判定公开-apibindprovider)
  - [14.1 接口](#141-接口)
  - [14.2 注册示例](#142-注册示例)
  - [14.3 判定行为](#143-判定行为)
  - [14.4 与 VE 版本限制的区别](#144-与-ve-版本限制的区别)

---

## 一、项目结构

```
public-VelocityEssentials/
├── README.md
└── VelocityEssentials-mods/
    ├── gradlew(.bat)              # 唯一构建入口
    ├── settings.gradle.kts        # 五个版本作为 included build
    ├── build.gradle.kts           # 版本任务（dist12111 / dist261 ...）
    ├── keys/auth.key              # 构建期 HMAC 密钥（五个版本共用一份，首次构建自动生成）
    ├── plugin/                    # 服务端插件（Maven，五个版本共用）
    │   ├── velocity/              # 代理插件
    │   └── paper/                 # 子服桥接
    ├── native/                    # 反作弊核心源码与构建脚本（五个版本共用）
    └── 1.21.11/  26.1/  26.2/  26.3/  26.4/
        ├── common/ fabric/ neoforge/   # 模组本体
        └── dist/                       # 该版本的构建产物
```

为什么拆两份服务端插件：代理能看到"全网玩家在哪台服"，但箱子界面、游戏模式、世界坐标只有子服能做；基岩版原生表单又只有代理装了 Floodgate 才能发。所以命令与决策在**代理**，界面与执行在**子服**。

产物：

- 客户端模组（每个版本 `dist/` 下 4 个 jar）：`<版本>/dist/velocityessentials-fabric-1.2.0-native-<版本>.jar`、`<版本>/dist/velocityessentials-neoforge-1.2.0-native-<版本>.jar`，以及对应的 `-purejava` 包
- 服务端插件（统一放在根目录 `plugin/`）：`plugin/VelocityEssentials-1.0.0.jar`（代理）、`plugin/VelocityEssentialsBridge-1.0.0.jar`（子服）

---

## 二、部署

### 2.1 代理

1. `VelocityEssentials-1.0.0.jar` → `Velocity/plugins/`
2. 启动后自动生成 `plugins/VelocityEssentials/`
3. 重载配置：`/ve reload`（MOTD、维护等即时生效；指令注册变更需重启）

### 2.2 子服

1. `VelocityEssentialsBridge-1.0.0.jar` → 每台子服的 `plugins/`（**必须全部替换**）
2. 通道名固定为 `ve:*`，代理与子服版本不一致会导致跨服功能失效

### 2.3 客户端

1. Fabric：把 `velocityessentials-fabric-1.2.0-*.jar` 放进 `.minecraft/mods/`（如 `velocityessentials-fabric-1.2.0-native-26.3.jar`）
2. NeoForge：把 `velocityessentials-neoforge-1.2.0-*.jar` 放进 `.minecraft/mods/`
3. 按平台选包：**Windows 用 `-native`，Android 等非 Windows 用 `-purejava`**（见 11.2）
4. `native` 包首次进服时会把反作弊核心 DLL 释放到 `.minecraft/lanyu/dll/`

与同类插件的冲突：

- **MiniMOTD**：删掉，否则两边都改 ping，最终显示取决于执行顺序
- **VelocityUtils 等带 brand 的插件**：把它们的 `brand.enabled` 设为 `false`

升级：直接替换 jar 重启。新版本新增的配置键会自动补进旧文件（只增不改，改前备份 `.bak`）。

---

## 三、配置文件

配置按模块拆分在同一目录，**每个模块文件顶部都有 `enabled: true/false` 总开关**。

| 文件 | 内容 | 关闭后 |
|---|---|---|
| `config.yml` | 核心：语言、跨服限制、F3 品牌；资源包 `pack-host` / `resource-packs`；子服版本 `server-versions` | —（无总开关） |
| `servers.yml` | 玩法池 `modes`、大厅 `hubs`、`/go` 别名 `go-servers` | `/pp`、`/go`、`/hub` 不注册 |
| `match.yml` | 匹配参数、人数采集、Floodgate、Tab 补全过滤 | 匹配与 `/pp`、`/go` 停用 |
| `moderation.yml` | 踢出黑名单、踢出提示、封禁重定向 | 黑名单踢人与封禁重定向停用 |
| `social.yml` | 喊话 `/hh`、邀请 `/yq`、公告 `/gg`、定时公告 | 这些指令与定时公告不启用 |
| `motd.yml` | MOTD 文案/图标/人数、维护初始配置 | MOTD 不再接管 |
| `hwid.yml` | HWID、设备密钥、模组检测、注入检测 | 安全检测全部停用 |
| `scan.yml` | native/纯 Java 环境快照的判定规则、`min-mod-version` | 只采集不判定 |
| `datastore.yml` | 举报库、LiteBans 只读库、称号库 | 举报持久化与管理台停用 |
| `partyandfriends.yml` | 组队、好友、命令名与别名、队伍/好友库 | `/party`、`/zd`、`/friend`、`/hy` 不注册 |
| `messages_zh_CN.yml` / `messages_en_US.yml` / `messages_zh_TW.yml` | 全部提示文案（主消息 legacy `&`；工具箱段落 MiniMessage） | — |
| `consent.yml` | 设备信息采集确认弹窗的标题与正文（首次启动生成，legacy `&`） | — |
| `maintenance.yml` | 维护开关与白名单（运行时写入） | — |

配置补全规则：

- 缺失键连同注释整段插入，已有键的值/顺序/注释不动
- 用户数据节（`modes`、`go-servers`、`hubs`、`kick-blacklist`）不参与补全
- 改前备份为 `<文件名>.bak`，控制台列出本次补齐项

客户端模组配置：`lanyu/config/velocityessentials-hud.json`（1.21.11）；26.1–26.4 沿用 `lanyu/config/lanyuservermods-hud.json`（HUD 布局、按键等），删除后按默认值重建。

客户端数据目录：`lanyu/`（未开启版本隔离为 `.minecraft/lanyu/`，开启版本隔离为 `.minecraft/versions/<版本>/lanyu/`），内部按 `dll/`、`config/`、`resourcepacks/` 分开存放。原版资源包目录已重定向到 `lanyu/resourcepacks/`（放在这里的材质包启动时不会被删除），原版「打开材质包文件夹」按钮悬浮提示为“放在这里的材质包启动时不会删除”。

---

## 四、指令

所有指令名不区分大小写。`<必填>`、`[可选]`、`|` 表示二选一。

### 4.1 玩家指令

| 指令 | 说明 |
|---|---|
| `/pp <玩法>`（别名 `/match`） | 按玩法匹配进入。不带参数列出全部玩法 |
| `/pp <玩法> blackroom`（可简写 `br`） | 只匹配该玩法的黑屋池；没有配置黑屋服时直接提示不可用，不会回退正常池。标题与聊天栏提示同普通匹配 |
| `/go <别名>` | 快速进入 `go-servers` 里配置的服务器别名；**只接受别名，不接受 Velocity 注册服务器名**；`/go` 无参数列出别名（黑屋别名带 `[黑屋]` 标记）。普通别名仅非黑屋匹配状态玩家可进；黑屋别名所有人可进 |
| `/hub [编号]`（别名 `/lobby`） | 回大厅。无参数自动挑"在线且人数最少"的大厅；已在某个大厅时会换另一台；只有一台可用时提示"当前只有你所在的大厅可用，请稍后再试......" |
| `/gui`（别名 `/menu`） | 总台：组队 / 举报 / 回大厅（Java 版箱子，基岩版表单） |
| `/report [玩家]`（别名 `/r`、`/jb`） | 举报。无参数选择当前服玩家，带 ID 时全网查询 |
| `/backlogin`（别名 `/bl`） | 从小黑屋返回登录服 |
| `/ve help`（别名 `/velocityessentials`） | 查看可用子指令（按权限过滤） |

匹配与 `/go` 的聊天栏反馈：

- `/pp`：`✔正在为你匹配 <玩法>......`（✔ 绿、文字白、玩法黄）；失败 `×没有可用的房间，请稍后再试......`（× 深红、文字浅红）
- `/go`：`✔正在发送到 <别名>......`；发送失败或普通 go 被黑屋状态拦截时，聊天栏提示失败，并将标题改为 `发送失败`、副标题改为 `房间已满或不可用`（消息键 `go-failed-title` / `go-failed-subtitle`）

### 4.2 管理员指令

| 指令 | 权限 | 说明 |
|---|---|---|
| `/ve list` | `admin.velocityessentials.list` | 按玩法列出玩家分布 |
| `/ve player <玩家>` | `admin.velocityessentials.list` | 查询玩家所在子服 |
| `/ve tp <玩家>` | `admin.velocityessentials.teleport` | 隐身传送到该玩家所在位置 |
| `/ve tphere <玩家...>` | `admin.velocityessentials.teleport` | 把一个或多个玩家传送到你所在位置 |
| `/gm1` | `admin.velocityessentials.report` | 举报管理台：聚合全网举报、隐身传送、进入处罚流程 |
| `/ve reload` | `admin.velocityessentials.reload` | 重载配置与消息 |
| `/ve debug [refresh]` | `admin.velocityessentials.debug` | 查看子服缓存 / 手动 ping 一次 |
| `/ve debug list` | `admin.velocityessentials.debug` | 列出当前在线且环境检测异常的玩家，并在每名玩家后显示具体异常问题 |
| `/ve debug <玩家>` | `admin.velocityessentials.debug` | 查看该玩家的设备码、模组、DLL、进程与检测结果（含环境检测命中） |
| `/ve hwid reset <玩家>` | `admin.velocityessentials.hwid` | 撤销该玩家的设备密钥登记与信息采集同意：换机/重装导致公钥不一致时用它重置（下次进服重新登记、重新弹窗） |
| `/ve info` | `ve.command.info` | 查看插件、子服在线人数、版本限制与资源包状态 |
| `/ve pack ...` | `ve.command.pack` | 资源包托管：查看、重载、刷新（`/ve pack help`） |
| `/ve plugin ...` | `ve.command.plugin` | 插件热加载：查看 / 加载 / 卸载 / 重载（`/ve plugin help`） |

### 4.3 组队指令

根指令 `/party`，别名 `/zd`。

| 指令 | 说明 |
|---|---|
| `/zd c`（`create/new`） | 创建队伍并生成组队码 |
| `/zd j <组队码>`（`join`） | 加入队伍 |
| `/zd l`（`list/members`） | 查看队员 |
| `/zd q`（`leave/quit`） | 退出队伍 |
| `/zd tp`（`warp/gather`） | 集合：把队员拉到队长所在位置 |
| `/zd k <玩家>`（`kick`） | 踢出队员 |
| `/zd a <玩家>`（`approve`） | 审核通过入队申请 |
| `/zd o <玩家>`（`transfer`） | 转让队长 |
| `/zd i`（`info/code`） | 查看组队码 |
| `/zd s`（`settings`） | 队伍设置（点击文本切换） |
| `/zd settings k <on\|off>` | 个人跨平台匹配池开关（非队长设置） |
| `/zd settings blackroom\|br <on\|off>` | 个人黑屋匹配池开关 |

队长离线超过 `partyandfriends.yml` 的 `Party.LeaderOfflineDisbandSeconds`（默认 300 秒）自动解散；队内聊天 `/partychat`（别名 `/pc`）。

### 4.4 好友指令

根指令 `/friend`，别名 `/hy`。

| 指令 | 说明 |
|---|---|
| `/friend`（`/hy`） | 打开好友界面（基岩版原生表单 / Java 版聊天栏列表；启用 PAF GUI 时打开箱子界面） |
| `/friend add <玩家>` | 发送好友申请 |
| `/friend accept <玩家>` | 同意好友申请 |
| `/friend deny <玩家>` | 拒绝好友申请 |
| `/friend list [页码]` | 查看好友列表 |
| `/friend remove <玩家>` | 删除好友 |
| `/friend msg <玩家> <内容>` | 好友私聊（也可用 `/msg` / `/fmsg`） |
| `/friend tp <玩家>`（`jump` / `jumpto`） | 传送到好友所在服务器 |
| `/friend settings <requests\|teleport> <on\|off>` | 好友设置（是否接收申请、是否允许传送） |
| `/friend help` | 查看好友命令用法 |

- 私聊快捷指令默认 `/msg`（别名 `/fmsg`），回复默认 `/reply`（别名 `/r`）；若与 `/report` 的别名 `/r` 冲突，会自动只保留主命令名，可在 `partyandfriends.yml` 修改
- 好友申请有效期、好友上限、每页条数、禁用服务器等都在 `partyandfriends.yml` 的 `Friends` 与 `General` 节配置

### 4.5 社交指令

| 指令 | 别名 | 说明 |
|---|---|---|
| `/hh <内容>` | `/quanfu` | 全服喊话（冷却见 `social.yml`） |
| `/yq [内容]` | `/invite` | 全服邀请，其他玩家点击按钮直达你所在服务器 |
| `/gg <内容>` | `/quangao` | 全服公告（默认需 `admin.velocityessentials.announce`） |

定时公告在 `social.yml` 的 `auto-announce` 下配置，支持 MiniMessage 渐变。

### 4.6 维护指令

| 指令 | 权限 | 说明 |
|---|---|---|
| `/maintenance on` | `admin.velocityessentials.maintenance` | 开启维护（MOTD 立即切维护文案与图标） |
| `/maintenance off` | 同上 | 关闭维护 |
| `/maintenance status` | 同上 | 查看状态 |
| `/maintenance list` | 同上 | 查看白名单 |
| `/maintenance add <玩家>` | 同上 | 加入白名单 |
| `/maintenance remove <玩家>`（`del`） | 同上 | 移出白名单 |

维护期间白名单玩家与持维护权限者可登录。

### 4.7 子服桥接指令

以下指令在子服注册，转发给代理执行：

`/pp`、`/go`、`/hub`、`/gui`、`/gm1`、`/ppbridge status`（别名 `/ppb`）

`/ppbridge status` 用于自检：显示与代理的通道状态、子服名、在线人数上报情况。

### 4.8 VE 工具模块（运维工具箱）

工具箱已并入代理插件，**只保留三项功能**：资源包托管/下发、插件热重载、子服版本限制。命令挂在 `/ve` 下，配置已并入主配置 `config.yml`：

| 命令 | 说明 |
|---|---|
| `/ve pack ...` | 资源包托管：查看/刷新托管列表、重载规则；支持 HTTP 直链与本地目录托管 |
| `/ve plugin ...` | 插件热加载：查看已加载插件、加载/卸载/重载指定 jar（高风险，开启前请确认可以接受热卸载不彻底） |
| `/ve info` | 插件、子服在线人数、版本限制、资源包状态 |
| `/ve reload` | 重载 `config.yml`、资源包与子服版本限制 |

子服版本限制（`config.yml` 的 `server-versions` 段）：

```yaml
server-versions:
  enabled: true
  # 键名为 velocity.toml 中的子服名，未列出的子服不限制
  servers:
    survival:
      min: "1.15"
    rpg:
      min: "1.15"
      deny: ["1.19.1", "1.19.2"]
    minigame:
      allow: ["1.20.1", "1.21.1"]
```

- `min` / `max` 包含边界，省略时跟随代理支持的范围
- `allow` 填写后客户端版本必须在列表内；`deny` 优先排除
- 版本名加引号，也可以直接填协议号
- 在玩家切服前检查；不满足时拒绝进入并给出当前版本、协议号与要求
- 配置加载失败时**拒绝所有切服**，避免绕过版本限制；`/ve reload` 成功后恢复

---

## 五、权限节点

| 权限节点 | 作用 | 建议默认 |
|---|---|---|
| `admin.velocityessentials.server` | 允许使用 `/server` 跨服（无此权限会被拦截） | OP |
| `admin.velocityessentials.report` | `/gm1` 举报管理台、举报消息点击处罚 | 管理员 |
| `admin.velocityessentials.teleport` | `/ve tp`、`/ve tphere`、举报消息里的隐身传送 | 管理员 |
| `admin.velocityessentials.list` | `/ve list`、`/ve player` | 管理员 |
| `admin.velocityessentials.reload` | `/ve reload` | OP |
| `admin.velocityessentials.debug` | `/ve debug`（子服缓存 / 玩家环境快照） | OP |
| `admin.velocityessentials.hwid` | `/ve hwid reset`，同时是 HWID/模组检测的豁免权限 | OP |
| `ve.admin` | VE 工具模块全部命令的超级权限 | OP |
| `ve.command` | VE 工具模块基础命令权限 | OP |
| `ve.command.info` | `/ve info` | OP |
| `ve.command.reload` | `/ve reload` | OP |
| `ve.command.pack` | `/ve pack` 全部子命令 | OP |
| `ve.command.plugin` | `/ve plugin` 全部子命令（可细分 `.list/.inspect/.load/.unload/.reload`） | OP |
| `admin.velocityessentials.maintenance` | `/maintenance` 全部子指令，维护期间可登录 | OP |
| `admin.velocityessentials.shout` | `/hh` 无视冷却 | 管理员 |
| `admin.velocityessentials.invite` | `/yq` 无视冷却 | 管理员 |
| `admin.velocityessentials.announce` | `/gg` 使用权限 | 管理员 |
| `admin.command.tabcomplete` | 查看全部命令的 Tab 补全（无此权限只看到白名单命令） | OP |

说明：

- 权限节点名以 `admin.velocityessentials.*` 为准，权限插件里按需分配
- 维护白名单与基岩版（Floodgate）玩家不受模组检测影响
- 注入检测命中时，管理员同样处理，没有特权

---

## 六、匹配与分流

匹配池来源 `servers.yml` 的 `modes`，每个玩法可分别配置：

```yaml
modes:
  生存:
    servers:        # Java 正常池
      Survive1: 100
    bedrock-servers:  # 基岩版池
      - lobby2
    black-servers:    # Java 黑屋池（未绑定认证玩家）
      - Ban
    bedrock-black-servers:
      - Ban
```

- 列表写法：不限制人数，使用子服 ping 上报的上限
- 映射写法（`服务器: 数字`）：覆盖子服上报的上限
- 玩家是否进黑屋池由认证状态决定；个人设置 `/pp settings blackroom on` 可强制只进黑屋池
- 基岩版与 Java 版默认分开匹配（`match.yml` 的 `separate-pools`），玩家可用 `/pp settings k on` 合并
- 匹配流程：筛选在线且未满 → 取人数最少 → 连接；全部失败时聊天栏给出统一失败提示

回大厅 `/hub`：

- 无参数：排除当前所在大厅，挑在线且人数最少的一台
- 带编号：跳 `hubs` 里指定编号；编号不存在时提示通用失败
- 快速连按会被忽略，避免"正在连接中"报错


### `/go` 快速传送与黑屋 go

`servers.yml` 的 `go-servers` 配置示例：

```yaml
go-servers:
  # 普通 go：仅非黑屋匹配状态玩家可进
  SMP: "SMP"
  # 黑屋 go：所有人可进（服务器名后加英文逗号和 true）
  黑屋: "blackroom-1, true"
```

- `/go` 只支持 `go-servers` 里配置的别名，不会把参数当作 Velocity 注册服务器名直接连接，也不会转交给 `/pp` 玩法匹配；未知别名直接提示“未知的传送目标”
- 普通 go 别名：玩家处于黑屋匹配状态（个人黑屋、系统强制黑屋、HWID 限制或当前位于专属黑屋服）时直接拦截并提示不可用/已满，不发送“正在发送”
- 黑屋 go 别名（`别名: "服务器名, true"`）：允许所有玩家执行，包括正常玩家和黑屋匹配状态玩家
- 只支持两种写法：普通 `别名: "服务器名"`，黑屋 `别名: "服务器名, true"`（仅逗号后的 `true` 被识别为黑屋标记）
- 不再支持映射、列表、`go-blackroom-aliases`、`type: blackroom` 以及 `yes` / `1` / `黑屋` 等其他标记写法
- `/go` 发送失败（目标未注册、服务端拒绝/已满或普通 go 被拦截）时，聊天栏和标题同步提示失败

---

## 七、客户端安全

### 7.1 模组检测

| 值 | 行为 |
|---|---|
| `1` | 不检测 |
| `2` | 宽限期后仍未上报 HWID → 进黑屋（与 HWID 黑名单一致，静默分流） |
| `3` | 宽限期后仍未上报 HWID → 直接踢出 |

白名单与 `admin.velocityessentials.hwid` 豁免；基岩版永不判定。

### 7.2 注入检测

| 值 | 行为 |
|---|---|
| `1` | 不检测（仅采集快照） |
| `2` | 检测到 → 进黑屋（HWID 加入黑名单，走黑屋池），不封禁 |
| `3` | 检测到 → 直接封禁 |
| `4` | 检测到 → 进黑屋；**只有被举报时才封禁**；举报时目标不在线或未登录则不补封 |

命中记录写入 `plugins/VelocityEssentials/logs/inject-YYYY-MM-DD.log`，包含玩家、UUID、HWID、命中项与 agents/dlls/mods/processes/flags，供分析。

- 同一会话内相同命中只报告一次，不会因周期扫描或环境短暂恢复反复报告；`/ve debug list` 可查看当前在线且环境检测异常的玩家及具体问题
- `scan.yml` 的 `known-fingerprints` 支持 jar 哈希、条目索引、元数据、包名前缀与作弊字符串指纹规则，命中类别显示为“指纹”
- 环境快照与命中结果可用 `/ve debug <玩家>` 查看

### 7.3 客户端认证

公开版**不再使用 `server-tag`**。鉴权分两层：

1. **首次设备登记**：代理下发一次性 nonce，客户端用构建期写入的 32 字节 HMAC 密钥对
   `nonce|hwid|version` 签名；代理用同一把密钥校验。
2. **日常登录**：客户端为每台设备生成 P-256（secp256r1）密钥对，公钥登记到代理；
   后续用私钥对 `nonce|hwid|version` 的 SHA-256 签名，代理只保存/校验公钥。
   同一 HWID 重新安装或换系统时，代理会自动把公钥重绑到新设备，不需要人工解绑。

密钥来源：

- 首次执行任意版本的构建（如 `dist263` 或 `distAll`）时生成 `VelocityEssentials-mods/keys/auth.key`
  （32 字节随机十六进制），五个版本共用一份，之后每次构建复用
- 构建脚本把同一把密钥写入 native 头文件、代理插件 `AuthKey`、客户端纯 Java 版 `JavaAuthKey`
- 代理与客户端必须使用同一把密钥；**更换密钥等于让现有客户端全部失效**，请备份 `keys/auth.key`

相关配置（`hwid.yml`）：

```yaml
hwid:
  require-auth: true
  # 客户端超过该秒数仍未完成认证/上报时按 mod-check-mode 处理
  grace-seconds: 30
```

- native 包在签名前会用 DLL 自己读到的硬件部件重算 HWID，对不上就拒绝签名；
  改包伪造的 HWID 拿不到签名，无法通过代理验证
- 纯 Java 包在非 Windows 使用，无法提供 DLL 级校验；Windows 上装纯 Java 包会被服务端踢出
- 基岩版不参与认证，按 `mod-check-mode` 的基岩版规则处理

### 7.4 设备指纹与反伪装

- HWID = `sha256(主板 UUID | 物理磁盘序列号 | CPUID)` 的小写十六进制前 32 位
- 不再读取 MAC 地址等易变/易伪造字段；重装系统、改注册表 `MachineGuid`、清游戏目录都不会改变 HWID
- 更换电脑、主板或物理硬盘（PhysicalDrive0）会得到新 HWID；DLL 在 `lx3` / `lx5` 签名前会用自己采集的硬件部件重算 HWID，对不上直接拒绝签名
- 三个硬件部件全部读不到时**不做兜底**：上报空 HWID + `HWID_READ_FAILED`，代理按未验证设备限制到黑屋
- Java 侧与 native 侧交叉校验硬件组合；不一致标记 `HWID_MISMATCH`
- `scan.yml` 内置 `HWID_SPOOFER`、`HWID_API_HOOK` 等规则，检测伪装器/硬件 API Hook
- 注入检测规则见 `scan.yml`；命中记录写入 `plugins/VelocityEssentials/logs/inject-YYYY-MM-DD.log`

### 7.5 纯 Java 包只在非 Windows 使用

- `*-purejava-<版本>.jar` 面向 Android（PojavLauncher 等）、Linux、macOS
- Windows 玩家必须用 `*-native-<版本>.jar`：若环境标记同时含 `JAVA_VERSION` 与 `OS_WIN`，代理直接踢出，提示固定为 `&c请使用 Windows 版本模组`
- 目的是防止"删掉 DLL 改用纯 Java 包"绕过 DLL 级检测；该判定不可通过配置关闭
- 客户端版本低于 `scan.yml` 的 `min-mod-version` 也会被踢出并提示更新

---

## 八、数据库

代理复用同一套 MySQL：`datastore.yml` 的 `report.mysql` 配置库地址，`report.mysql.table-prefix` 决定表前缀（默认 `pp_`；留空时 HWID/设备密钥表回退 `ve_`）。

| 表（以 `<前缀>` 表示） | 内容 |
|---|---|
| `<前缀>reports` | 举报记录 |
| `<前缀>hwid` | 本次会话的 UUID ↔ HWID |
| `<前缀>hwid_ban` | HWID 黑名单 |
| `<前缀>hwid_consent` | 设备信息采集同意记录 |
| `<前缀>scan` | 环境快照 |
| `<前缀>scan_hit` | 注入检测命中明细 |
| `<前缀>device_key` | 每设备 P-256 公钥登记 |
| `<前缀>player_settings` / `<前缀>invite_mute` / `<前缀>meta` | 玩家个人设置、全服邀请屏蔽、迁移标记 |

组队 / 好友表使用 `partyandfriends.yml` 的 `MySQL.TablePrefix`（默认 `ve_`）：

| 表 | 内容 |
|---|---|
| `ve_parties` / `ve_party_members` | 队伍与队员 |
| `ve_friends` / `ve_friend_settings` | 好友关系与好友设置 |

LiteBans 只读库与 PlayerTitle 称号库在 `datastore.yml` 的 `litebans-mysql` / `playertitle` 段配置。

未配置数据库（`datastore.yml` 的 `report.mysql.host` 留空）时自动降级为纯内存，举报照常广播，只是不落库；玩家个人设置也会只存内存，重启后恢复默认。

旧版的 `player-settings.properties` 会在首次启动时自动导入数据库，导入成功后删除该文件。

---

## 九、PlaceholderAPI 变量

子服（Paper/Spigot）需安装 PlaceholderAPI 与本插件的子服桥接 `VelocityEssentialsBridge`，代理端不需要装 PlaceholderAPI。变量按扩展前缀分两组：`subserver`（人数与状态）与 `ban`（封禁信息），扩展由桥接插件启动时自动注册（`persist = true`）。

### 9.1 人数变量

按子服：

| 变量 | 返回值 |
|---|---|
| `%subserver_online:<服务器>%` | 在线人数；子服离线时返回 `§c离线`（浅红，不带 ×） |
| `%subserver_status:<服务器>%` | `§a✔在线` / `§c✖离线` |
| `%subserver_state:<目标>%` | `§a✔正常` / `§e⚠拥挤` / `§c✖满员` / `§c✖离线` |
| `%subserver_onlineflag:<服务器>%` | `1` 在线 / `0` 离线 |
| `%subserver_pingok:<服务器>%` | 同上，别名 |

按玩法：

| 变量 | 返回值 |
|---|---|
| `%subserver_modeservers:<玩法>%` | 该玩法中在线且未满的子服数量 |
| `%subserver_modeonline:<玩法>%` | 该玩法总在线人数（只支持 pp 玩法名）；玩法全部离线或不是玩法名时返回 `§c离线` |
| `%subserver_proxyonline%` | 整个代理的在线人数（直接取 Velocity 玩家计数，非子服求和） |
| `%subserver_blackroomonline%` | 黑屋匹配池的在线玩家数；没人时显示 `0` |
| `%subserver_normalonline%` | 正常匹配池的在线玩家数（代理在线总人数减去黑屋池）；没人时显示 `0` |
| `%subserver_blackroomonline:<玩法>%` | 该玩法**黑屋服**的实际在线人数（只认 pp 玩法名）；池在线但没人时显示 `0`，黑屋服全部离线/未配置时显示 `§c离线` |
| `%subserver_normalonline:<玩法>%` | 该玩法**正常池**（Java + 基岩正常服）的实际在线人数（只认 pp 玩法名）；池在线但没人时显示 `0`，正常服全部离线/未配置时显示 `§c离线` |
| `%subserver_blackroomstate:<玩法>%` | 该玩法**黑屋池**的状态（只认 pp 玩法名，只看黑屋服）：`§a✔正常` / `§e⚠拥挤` / `§c✖满员` / `§c✖离线` |

**目标写法**

- `<服务器>`（仅用于 PlaceholderAPI 变量）支持 `/go` 别名与 Velocity 注册名（`velocity.toml`），均大小写不敏感；
  解析顺序：**先 `/go` 别名，再注册名**。注意 `/go` 命令本身只接受 `go-servers` 里的别名，不接受 Velocity 注册服务器名。
- `%subserver_modeonline:<玩法>%` **只接受 pp 玩法名**，不接受别名或注册名。
- `%subserver_state:<目标>%` 额外支持玩法名：先按别名/注册名匹配，匹配不到再按玩法名。
- 未知目标的离线文案：`online` / `modeonline` / `blackroomonline:<玩法>` / `normalonline:<玩法>` 为 `§c离线`；`status` / `state` / `blackroomstate` 为 `§c✖离线`。

**`state` 的判定**

- 单个子服：离线 → `✖离线`；在线 ≥ 上限 → `✖满员`；达到上限的 `crowded-percent` → `⚠拥挤`；否则 `✔正常`
- 玩法：**部分子服离线不影响结果**，只要还有在线服务器就按它们判断；
  只有该玩法全部服务器都离线时才显示 `✖离线`
- 稀有情况：在线服务器全部满员 → `✖满员`；全部达到拥挤阈值 → `⚠拥挤`
- 拥挤阈值在 **代理** 的 `match.yml` 配置（与人数采集放在一起，`/ve reload` 即时生效）：

```yaml
stats:
  crowded-percent: 85   # 在线达到上限的 85% 即显示 ⚠拥挤；设为 0 关闭该档
```

代理会把该阈值随人数快照一起下发，子服的 `VelocityEssentialsBridge` 不需要配置。

### 9.2 封禁变量

用于 ban 服（小黑屋）展示封禁详情，标识符为 `ban`，因此写法是 `%ban_<键>%`。

**数据来源**：代理通过 `datastore.yml` 的 `litebans` 只读连接查库，把结果按 UUID 推送到各子服；
子服只读本地缓存，不直接连库。IP 封禁的匹配也在代理侧完成。
因此玩家刚进子服的头一两秒可能查不到记录，计分板建议留空处理。

**查谁**：

- 不写参数：查当前查看变量的玩家（通常就是计分板的主人）
- 写 `:玩家名`：查指定玩家，例如 `%ban_reason:Steve%`、`%ban_until:Steve%`
- 目标名不存在或从未进服过：按"无记录"处理

| 变量 | 含义 | 示例 |
|---|---|---|
| `%ban_exists%` | 是否查到封禁记录 | `1` / `0` |
| `%ban_id%` | 封禁记录 ID（数据库主键） | `84` |
| `%ban_reason%` | 封禁原因 | `使用作弊程序` |
| `%ban_operator%` | 操作人名字，控制台封禁为 `Console` | `Console` / `Steve` |
| `%ban_operator_uuid%` | 操作人 UUID | `069a79f4-…` |
| `%ban_player%` | 被封玩家名（别名 `%ban_name%`） | `Steve` |
| `%ban_time%` | 封禁开始时间，格式由 `ban-format.date-pattern` 决定 | `2026-11-18 21:05:06` |
| `%ban_until%` | 解封时间；永久封禁显示 `ban-format.permanent` | `2026-11-25 21:05:06` |
| `%ban_remaining%` | 剩余时间（中文，便于阅读） | `6天23小时5分` |
| `%ban_countdown%` | 倒计时（定宽，适合计分板每秒刷新） | `6天 23:05:06` |
| `%ban_duration%` | 本次封禁总时长（开始 → 解封） | `7天` / `2小时` |
| `%ban_active%` | 是否仍在封禁中 | `1` / `0` |
| `%ban_ipban%` | 是否为 IP 封禁 | `1` / `0` |
| `%ban_scope%` | 生效范围，`*` 或空显示为"全服" | `全服` / `survival` |
| `%ban_today%` | 今日封禁人数（别名 `%ban_today_count%`、`%ban_bantoday%`），读取代理推送的缓存，不需要玩家有封禁记录 | `3` |

**格式细节**：

- `remaining`：`6天23小时5分`；不足 1 分钟显示秒；已到期显示 `已到期`；永久显示 `ban-format.permanent`
- `countdown`：`6天 23:05:06`，不足一天时只显示 `23:05:06`；已到期显示 `00:00:00`；永久显示 `ban-format.permanent`
- `duration`：最多到天/小时，不足一天时补分钟；永久显示 `ban-format.permanent`
- `time` / `until`：按 `ban-format.timezone`（默认 `Asia/Shanghai`）与 `ban-format.date-pattern` 格式化
- 无记录时：`exists` / `active` / `ipban` 返回 `0`，`player` 仍返回查询名，其余返回 `ban-format.empty`（默认空串）
- 未识别的键返回 `null`，PAPI 会原样显示占位符，可用来排查拼写
- `%ban_today%` 也可直接写在代理的公告 / MOTD 文案里，由代理侧替换为今日封禁人数

**子服 `config.yml` 配置**：

```yaml
ban-format:
  permanent: "永久"
  empty: ""
  date-pattern: "yyyy-MM-dd HH:mm:ss"
  timezone: "Asia/Shanghai"
```

**计分板示例**（ban 服）：

```yaml
lines:
  - "&8&m----------------"
  - "&c原因: &f%ban_reason%"
  - "&c剩余: &f%ban_remaining%"
  - "&7倒计时: &f%ban_countdown%"
  - "&7操作人: &f%ban_operator%"
  - "&8&m----------------"
```


---

## 十、消息与本地化

- 全部提示在 `messages_zh_CN.yml`，使用 legacy `&` 颜色码，支持 `%占位符%`
- `config.yml` 的 `lang` 决定加载哪个后缀的文件
- 升级时缺失的消息键会自动补齐

---

## 十一、客户端模组

### 11.1 功能

- 全服喊话 / 邀请 / 公告的屏幕跑马灯（由代理推送）
- PvP HUD、计分板层与 HUD 位置编辑器（配置：`lanyu/config/velocityessentials-hud.json`）
- 替换原版暂停菜单、客户端设置界面
- 玩家进服时的窗口标题与图标、更新日志面板
- 设备信息采集同意窗口
- 设备指纹（HWID）与环境快照上报，供代理的封禁 / 注入检测联动
- 首次设备登记（HMAC）与每设备 P-256 签名，替代旧版 `server_tag`
- 反作弊核心 DLL（native）与纯 Java 采集两条链路，由代理统一判定

### 11.2 按平台选包

| 平台 | 应安装 | 检测方式 |
|---|---|---|
| Windows PC（Java 版启动器） | `*-native-<版本>.jar` | 反作弊核心 DLL + 纯 Java 采集 |
| Android（PojavLauncher / Fold Craft 等）、Linux、macOS | `*-purejava-<版本>.jar` | 纯 Java 采集（无 DLL） |

- `native` 包内含 `wutil_x64.dll`（原样存放，运行时直接释放到游戏目录 `lanyu/dll/`），只面向 Windows
- `purejava` 包不含 DLL，Android 等非 Windows 设备用它，体积更小
- 在非 Windows 上误装 `native` 包不会报错：`NativeCore` 检测到系统不是 Windows 会直接跳过并写日志，自动回落纯 Java 采集
- 反过来，**Windows 上装 `purejava` 会被服务端踢出**：环境标记同时含 `OS_WIN` 与 `JAVA_VERSION` 时，代理直接断开并提示"请使用 Windows 版本模组"（见 [7.5](#75-纯-java-包只在非-windows-使用)）
- 两种包走同一套认证协议与同一把构建期密钥，服务端无需区分

构建（在 `VelocityEssentials-mods/` 下执行）：

```powershell
# 单个版本（如 26.3）
.\gradlew.bat dist263
# 全部版本
.\gradlew.bat distAll
```

可选命令：`dist12111` / `dist261` / `dist262` / `dist263` / `dist264` / `distAll` / `versions`。

- 模组的 HMAC 密钥来自根目录 `keys/auth.key`（五个版本共用），首次构建自动生成，后续复用
- native 包内含构建期编译的 `wutil_x64.dll`（原样打包，不加密、不压缩）；纯 Java 包不含 DLL
- DLL 只负责采集与签名（模块、进程、hook、调试器、设备码），判定规则在代理的 `scan.yml`
- DLL 运行时释放到 `.minecraft/lanyu/dll/`，不会写入系统目录

---

## 十二、常见问题

**Q：跨服匹配/组队没反应**
子服 jar 版本需与代理一致；通道名为 `ve:*`，只换代理会导致对不上。

**Q：`/hub` 提示"该功能暂时不可用"**
通常是目标大厅离线或满员，具体原因写在代理控制台。快速连按不会再触发该提示。

**Q：玩家能看到命令但执行提示无权限**
检查权限插件是否分配了对应 `admin.velocityessentials.*` 节点；Tab 补全另受 `admin.command.tabcomplete` 控制。

**Q：升级后配置文件被改写了**
只在检测到缺失键时补写，并备份 `.bak`；用户数据节不会被动。

**Q：MOTD 不生效**
确认没有安装 MiniMOTD，且 `motd.yml` 的 `enabled` 为 `true`。

**Q：玩家进了服务器但 HWID 一直是空的**
先确认客户端与代理使用的是同一把 `keys/auth.key`（见 7.3）。密钥不一致会认证失败；控制台日志会打印认证失败原因。`native` 包还需确认 DLL 已正常释放且未被杀软拦截。

**Q：客户端卡在"正在配置"**
确认模组与 Minecraft 版本匹配（`1.21.11` 或 `26.1`–`26.4`，26.x 需 Java 25），并检查 `.minecraft/lanyu/dll/wutil_x64.dll` 是否被杀软拦截。

---

## 十三、构建

### 13.1 前置条件

| 依赖 | 说明 |
|---|---|
| JDK 25 | 26.x 的 Gradle 编译需要；由 `VelocityEssentials-mods/gradle.properties` 的 `org.gradle.java.home` 指定（插件 Maven 构建用 `lanyu.jdk25`） |
| JDK 21 | 仅 `1.21.11` 的 NeoForge `createMinecraftArtifacts` 需要；由 `org.gradle.java.installations.paths` 指定 |
| Maven | 3.9.9；由 `lanyu.maven` 指定（默认 `../../maven/apache-maven-3.9.9`） |
| MSVC | Visual Studio C++ 工具链，编译 `wutil_x64.dll`（路径写在 `native/build_native.cmd`） |
| Python | 3.x（`python` 在 PATH），生成密钥与字符串表 |

上述工具路径均可在 `gradle.properties` 与 `native/build_native.cmd` 中按本机环境调整。

### 13.2 一键构建

```powershell
cd d:\wwwroot\mc.bladehonor.icu\plugins\public-VelocityEssentials\VelocityEssentials-mods
.\gradlew.bat distAll      # 五个版本全部构建
.\gradlew.bat dist263      # 或只构建某一个版本
```

`distAll` 会依次驱动五个版本，每个版本执行：

1. `genAuthKey`：读取或生成根目录 `keys/auth.key`（五版本共用），写入 `native/build/auth_key.h`、插件 `AuthKey.java`、模组 `JavaAuthKey.java`
2. `buildNative`：编译 `native/lanyu_ac.cpp` 为 `native/build/wutil_x64.dll`
3. `copyNative`：把 DLL 原样复制到 `common/src/main/resources/assets/velocityessentials/native/`（不加密、不压缩）
4. `:fabric:build` / `:neoforge:build`：编译 native 版模组
5. `buildModsPureJava`：编译纯 Java 版模组
6. `buildPlugin`：在根目录 `plugin/` 用 Maven `clean package` 构建 `velocity`、`paper`
7. `collectMods` / `collectPlugin`：把 4 个模组 jar 复制到该版本的 `dist/`，2 个插件 jar 放到根目录 `plugin/`

所有版本构建完成后，每个版本目录下的 `dist/` 各有 4 个模组产物；两个插件 jar 统一在根目录 `plugin/`。

### 13.3 单独编译

允许单独编译某个版本或某个模块：

```powershell
cd d:\wwwroot\mc.bladehonor.icu\plugins\public-VelocityEssentials\VelocityEssentials-mods

# 只生成/复用密钥（以 26.3 为例）
.\gradlew.bat -p 26.3 genAuthKey

# 只编译 native DLL（含密钥头文件）
.\gradlew.bat -p 26.3 buildNative

# 只编译 native 版模组
.\gradlew.bat -p 26.3 :fabric:build
.\gradlew.bat -p 26.3 :neoforge:build

# 只编译纯 Java 版模组（Android 等非 Windows）
.\gradlew.bat -p 26.3 :fabric:buildPureJava
.\gradlew.bat -p 26.3 :neoforge:buildPureJava

# 只编译插件并复制到根目录 plugin/
.\gradlew.bat -p 26.3 buildPlugin collectPlugin
```

直接调用 Maven 单独编译某个插件模块：

```powershell
cd d:\wwwroot\mc.bladehonor.icu\plugins\public-VelocityEssentials\VelocityEssentials-mods\plugin
$env:JAVA_HOME='D:\wwwroot\mc.bladehonor.icu\plugins\jdk25'
$env:TMP='D:\wwwroot\mc.bladehonor.icu\plugins\public-VelocityEssentials\VelocityEssentials-mods\build\mvn-tmp'
$env:TEMP=$env:TMP
D:\wwwroot\mc.bladehonor.icu\plugins\maven\apache-maven-3.9.9\bin\mvn.cmd -o -f pom.xml -pl velocity -am clean package -DskipTests
D:\wwwroot\mc.bladehonor.icu\plugins\maven\apache-maven-3.9.9\bin\mvn.cmd -o -f pom.xml -pl paper -am clean package -DskipTests
```

单独 Maven 构建不会自动复制到根目录 `plugin/`，需要再执行 `.\gradlew.bat -p <版本> collectPlugin`，或手动复制 `plugin/*/target/*.jar` 到 `plugin/`。

### 13.4 产物

模组产物在每个版本目录 `<版本>/dist/` 下（4 个 jar）：

| 产物 | 路径 |
|---|---|
| Fabric native | `<版本>/dist/velocityessentials-fabric-1.2.0-native-<版本>.jar` |
| Fabric 纯 Java | `<版本>/dist/velocityessentials-fabric-1.2.0-purejava-<版本>.jar` |
| NeoForge native | `<版本>/dist/velocityessentials-neoforge-1.2.0-native-<版本>.jar` |
| NeoForge 纯 Java | `<版本>/dist/velocityessentials-neoforge-1.2.0-purejava-<版本>.jar` |

插件产物统一在根目录 `plugin/` 下（2 个 jar）：

| 产物 | 路径 |
|---|---|
| 代理 | `plugin/VelocityEssentials-1.0.0.jar` |
| 子服 | `plugin/VelocityEssentialsBridge-1.0.0.jar` |

说明：

- 密钥只在首次构建时生成；**请备份 `keys/auth.key`**，丢失后旧客户端全部需要重新配套
- 构建脚本会先 `clean` 插件 `target/`，避免已删除的类/语言文件残留在 jar 中
- 仓库不保留 `build/`、`target/`、`.gradle/` 等编译缓存，构建时自动重建

---

## 十四、认证判定：公开 API（BindProvider）

公开版**不内置认证系统，也不依赖任何特定认证插件**。如果需要对未认证玩家做限制，
由服主自己的插件实现 `com.bladehonor.ve.bridge.BindBridge.BindProvider` 并注册进来。

### 14.1 接口

`com.bladehonor.ve.bridge.BindBridge.BindProvider`

| 方法 | 说明 |
|---|---|
| `boolean isDeniedServer(String serverName)` | 该子服是否要求玩家已认证 |
| `CompletableFuture<Boolean> isBound(Player player)` | 玩家是否已认证；请让 Future 正常完成 |
| `boolean isEnabled()` | 接入方是否启用，默认 `true` |

容错约定：

- `isBound` 抛异常 / 返回 `null` / Future 异常完成 → 按“已认证”保守放行
- `isDeniedServer` 抛异常 → 按“不要求认证”处理
- 未注册 provider → 所有玩家按“已认证”处理

### 14.2 注册示例

在第三方插件的 `ProxyInitializeEvent` 中注册：

```java
VelocityEssentials ve = server.getPluginManager()
        .getPlugin("velocityessentials")
        .flatMap(PluginContainer::getInstance)
        .filter(VelocityEssentials.class::isInstance)
        .map(VelocityEssentials.class::cast)
        .orElse(null);

if (ve != null) {
    ve.getBindBridge().register(new BindBridge.BindProvider() {
        @Override
        public boolean isDeniedServer(String serverName) {
            return serverName.startsWith("auth");   // 例：auth-1 / auth-2 需要认证
        }

        @Override
        public CompletableFuture<Boolean> isBound(Player player) {
            return CompletableFuture.supplyAsync(
                    () -> database.isBound(player.getUniqueId()));
        }
    });
}
```

如果第三方插件不想依赖 VelocityEssentials 的 jar，可以用反射获取 `getBindBridge()`，
再调用 `register(BindProvider)`（需要自行声明同名接口）；推荐直接依赖插件 jar 使用上面的强类型写法。

### 14.3 判定行为

- 未注册：所有玩家按“已认证”处理，`/pp` 走正常池
- 已注册：玩法池中存在 `isDeniedServer == true` 的服务器时，`isBound` 为 `false`
  的玩家改走该玩法的黑屋池（`black-servers` / `bedrock-black-servers`）
- 黑屋池未配置或已满 → 统一提示“没有可用的房间”
- 重复注册覆盖旧实现，`register(null)` 清空

### 14.4 与 VE 版本限制的区别

- **认证判定**：是否已完成账号认证，决定进正常池还是黑屋池（本节）
- **子服版本限制**：客户端协议版本是否允许进入某子服（见 [4.8](#48-ve-工具模块运维工具箱)）
