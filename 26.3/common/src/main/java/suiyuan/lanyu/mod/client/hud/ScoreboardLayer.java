package suiyuan.lanyu.mod.client.hud;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.util.Comparator;
import java.util.List;

/**
 * 计分板侧边栏：照抄原版布局，但固定不显示分数数字，
 * 并且「计分板背景透明」开关打开时去掉那两块半透明黑底。
 */
public final class ScoreboardLayer {

    /** 原版的排序：分数高的在上，分数相同按名字排序 */
    private static final Comparator<PlayerScoreEntry> ORDER =
            Comparator.comparingInt(PlayerScoreEntry::value)
                    .reversed()
                    .thenComparing((PlayerScoreEntry entry) -> entry.ownerName().getString(),
                            String.CASE_INSENSITIVE_ORDER);

    private ScoreboardLayer() {
    }

    public static void render(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null) {
            return;
        }
        Scoreboard scoreboard = client.level.getScoreboard();

        // 与原版一致：优先用玩家队伍颜色对应的显示槽，其次才是 SIDEBAR
        Objective objective = null;
        PlayerTeam team = scoreboard.getPlayersTeam(client.player.getScoreboardName());
        if (team != null) {
            DisplaySlot slot = team.getColor().map(net.minecraft.world.scores.TeamColor::displaySlot).orElse(null);
            if (slot != null) {
                objective = scoreboard.getDisplayObjective(slot);
            }
        }
        Objective shown = objective != null ? objective : scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR);
        if (shown == null) {
            return;
        }
        // 不要调用 graphics.nextStratum()：HUD 元素共享同一个 GuiGraphicsExtractor，
        // 提升 stratum 会影响之后渲染的原版 HUD（护甲条 / 血条会错层、错位跳动）。
        display(graphics, shown, client);
    }

    private static void display(GuiGraphicsExtractor graphics, Objective objective, Minecraft client) {
        Scoreboard scoreboard = objective.getScoreboard();
        List<Entry> entries = scoreboard.listPlayerScores(objective).stream()
                .filter(entry -> !entry.isHidden())
                .sorted(ORDER)
                .limit(15L)
                .map(entry -> new Entry(PlayerTeam.formatNameForTeam(
                        scoreboard.getPlayersTeam(entry.owner()), entry.ownerName())))
                .toList();

        Component title = objective.getDisplayName();
        int titleWidth = client.font.width(title);
        int width = titleWidth;
        for (Entry entry : entries) {
            width = Math.max(width, client.font.width(entry.name()));
        }

        int count = entries.size();
        int baseY = graphics.guiHeight() / 2 + count * 9 / 3;
        int x = graphics.guiWidth() - width - 3;
        int top = baseY - count * 9;

        // 原版这里有两块底：标题下 0.4 不透明、条目区 0.3 不透明，这里按开关决定画不画
        if (!PvpHud.settings().clearScoreboard) {
            graphics.fill(x - 2, top - 9 - 1, x + width + 2, top - 1,
                    client.options.getBackgroundColor(0.3F));
            graphics.fill(x - 2, top - 1, x + width + 2, baseY - 1,
                    client.options.getBackgroundColor(0.4F));
        }

        graphics.text(client.font, title, x + width / 2 - titleWidth / 2, top - 9, -1, false);
        for (int i = 0; i < count; i++) {
            graphics.text(client.font, entries.get(i).name(),
                    x, baseY - (count - i) * 9, -1, false);
        }
    }

    /** 一行计分板条目（只有名字，分数固定隐藏） */
    private record Entry(Component name) {
    }
}
