package tacticalview.core.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import tacticalview.core.anim.AnimationPlayer;

/**
 * 调试指令解释器（与 Minecraft 无关，可单元测试）。游戏里的 /tv 指令只是把参数原样交给 {@link #execute}，
 * 再把返回的每一行显示出来。动画序号一律从 1 开始（和 status / list 显示的一致）。
 */
public final class DebugConsole {
    public static final List<String> COMMANDS = List.of(
            "help", "status", "list", "play", "next", "prev", "restart", "pause", "resume", "seek", "speed",
            "mode", "fade", "pose", "scale", "yaw", "offset", "here", "light", "emissive", "blend", "layers", "announce", "reset");

    private final AnimationPlayer player;
    private final DebugSettings s;
    private final Supplier<String> modelInfo;

    /** @param player 没有动画的模型传 null，动画相关指令会提示不可用。 */
    public DebugConsole(AnimationPlayer player, DebugSettings settings, Supplier<String> modelInfo) {
        this.player = player;
        this.s = settings;
        this.modelInfo = modelInfo;
    }

    public List<String> execute(String line) {
        List<String> out = new ArrayList<>();
        String[] a = line == null || line.isBlank() ? new String[0] : line.trim().split("\\s+");
        String cmd = a.length == 0 ? "status" : a[0].toLowerCase(Locale.ROOT);
        try {
            run(cmd, a, out);
        } catch (NumberFormatException e) {
            out.add("参数不是有效数字：" + line + "（输入 /tv help 查看用法）");
        }
        return out;
    }

    private boolean needPlayer(List<String> out) {
        if (player == null || player.clipCount() == 0) {
            out.add("当前模型没有动画。");
            return false;
        }
        return true;
    }

    private void run(String cmd, String[] a, List<String> out) {
        switch (cmd) {
            case "help" -> help(out);
            case "status" -> status(out);
            case "list" -> {
                if (!needPlayer(out)) return;
                for (int i = 0; i < player.clipCount(); i++) {
                    out.add((i == player.index() ? "▶ " : "   ") + (i + 1) + ". " + player.shortName(i)
                            + "  " + fmt(player.clipDuration(i)) + "s");
                }
            }
            case "play" -> {
                if (!needPlayer(out)) return;
                if (a.length < 2) { out.add("用法：/tv play <序号|名称>"); return; }
                int target = -1;
                if (a[1].matches("\\d+")) {
                    target = Integer.parseInt(a[1]) - 1;
                } else {
                    List<Integer> hits = player.find(a[1]);
                    if (hits.size() > 1) {
                        StringBuilder sb = new StringBuilder("名称不唯一，匹配到：");
                        for (int i : hits) sb.append(' ').append(i + 1).append('.').append(player.shortName(i));
                        out.add(sb.toString());
                        return;
                    }
                    if (hits.size() == 1) target = hits.get(0);
                }
                if (!player.play(target)) { out.add("找不到动画：" + a[1] + "（/tv list 查看）"); return; }
                out.add("播放 " + clipLabel(target));
            }
            case "next" -> { if (needPlayer(out)) { player.next(); out.add("播放 " + clipLabel(player.index())); } }
            case "prev" -> { if (needPlayer(out)) { player.prev(); out.add("播放 " + clipLabel(player.index())); } }
            case "restart" -> { if (needPlayer(out)) { player.restart(); out.add("重新播放 " + clipLabel(player.index())); } }
            case "pause" -> { if (needPlayer(out)) { player.setPaused(true); out.add("已暂停（/tv resume 继续）"); } }
            case "resume" -> { if (needPlayer(out)) { player.setPaused(false); out.add("继续播放"); } }
            case "seek" -> {
                if (!needPlayer(out)) return;
                if (a.length < 2) { out.add("用法：/tv seek <秒>"); return; }
                player.seek(Float.parseFloat(a[1]));
                out.add("跳到 " + fmt(player.time()) + " / " + fmt(player.duration()) + "s");
            }
            case "speed" -> {
                if (!needPlayer(out)) return;
                if (a.length < 2) { out.add("用法：/tv speed <0~16>（当前 " + fmt(player.speed()) + "x）"); return; }
                player.setSpeed(Float.parseFloat(a[1]));
                out.add("速度 " + fmt(player.speed()) + "x");
            }
            case "mode" -> {
                if (!needPlayer(out)) return;
                if (a.length < 2) { out.add("用法：/tv mode <playlist|loop|once>（当前 " + player.mode() + "）"); return; }
                switch (a[1].toLowerCase(Locale.ROOT)) {
                    case "playlist", "seq", "all" -> player.setMode(AnimationPlayer.Mode.PLAYLIST);
                    case "loop" -> player.setMode(AnimationPlayer.Mode.LOOP);
                    case "once" -> player.setMode(AnimationPlayer.Mode.ONCE);
                    default -> { out.add("模式只能是 playlist / loop / once"); return; }
                }
                out.add("模式 " + player.mode());
            }
            case "fade" -> {
                if (!needPlayer(out)) return;
                if (a.length < 2) { out.add("用法：/tv fade <秒>（当前 " + fmt(player.fadeSeconds()) + "，0 = 硬切）"); return; }
                player.setFadeSeconds(Float.parseFloat(a[1]));
                out.add("淡入淡出 " + fmt(player.fadeSeconds()) + "s");
            }
            case "pose" -> {
                if (a.length < 2) { out.add("用法：/tv pose <anim|rest>（当前 " + (s.restPose ? "rest" : "anim") + "）"); return; }
                s.restPose = a[1].equalsIgnoreCase("rest");
                out.add(s.restPose ? "显示静息姿态" : "显示动画姿态");
            }
            case "scale" -> {
                if (a.length < 2) { out.add("用法：/tv scale <倍数>（当前 " + fmt(s.scale) + "）"); return; }
                s.scale = clamp(Float.parseFloat(a[1]), 0.05f, 20f);
                out.add("缩放 " + fmt(s.scale));
            }
            case "yaw" -> {
                if (a.length < 2) { out.add("用法：/tv yaw <角度>（当前偏移 " + fmt(s.yawOffsetDeg) + "°）"); return; }
                s.yawOffsetDeg = Float.parseFloat(a[1]);
                out.add("朝向偏移 " + fmt(s.yawOffsetDeg) + "°");
            }
            case "offset" -> {
                if (a.length < 4) { out.add("用法：/tv offset <x> <y> <z>（世界坐标偏移，当前 "
                        + fmt(s.offsetX) + " " + fmt(s.offsetY) + " " + fmt(s.offsetZ) + "）"); return; }
                s.offsetX = Float.parseFloat(a[1]);
                s.offsetY = Float.parseFloat(a[2]);
                s.offsetZ = Float.parseFloat(a[3]);
                out.add("位置偏移 " + fmt(s.offsetX) + " " + fmt(s.offsetY) + " " + fmt(s.offsetZ));
            }
            case "here" -> {
                Runnable r = s.onReanchor;
                if (r != null) { r.run(); out.add("已把模型放到你面前"); } else out.add("渲染器未就绪");
            }
            case "light" -> {
                if (a.length < 3) { out.add("用法：/tv light <方块光0~15> <天空光0~15>（当前 "
                        + fmt(s.blockLight) + " " + fmt(s.skyLight) + "）"); return; }
                s.blockLight = clamp(Float.parseFloat(a[1]), 0f, 15f);
                s.skyLight = clamp(Float.parseFloat(a[2]), 0f, 15f);
                out.add("光照 方块 " + fmt(s.blockLight) + " / 天空 " + fmt(s.skyLight));
            }
            case "emissive" -> {
                if (a.length < 2) { out.add("用法：/tv emissive <倍率>（当前 " + fmt(s.emissiveMul) + "）"); return; }
                s.emissiveMul = clamp(Float.parseFloat(a[1]), 0f, 20f);
                out.add("自发光倍率 " + fmt(s.emissiveMul));
            }
            case "blend" -> {
                if (a.length < 2) { out.add("用法：/tv blend <on|off>（当前 " + (s.blendPass ? "on" : "off") + "；off = 不画半透明部分，用来排查）"); return; }
                s.blendPass = a[1].equalsIgnoreCase("on");
                out.add("半透明部分 " + (s.blendPass ? "开" : "关"));
            }
            case "layers" -> {
                if (a.length < 2) { out.add("用法：/tv layers <1~512>（当前 " + s.blendLayers + "；半透明按深度分的层数，越大顺序越准、绘制次数越多）"); return; }
                s.blendLayers = Math.max(1, Math.min(512, Integer.parseInt(a[1])));
                out.add("半透明深度层数 " + s.blendLayers);
            }
            case "announce" -> {
                if (a.length < 2) { out.add("用法：/tv announce <on|off>（当前 " + (s.announce ? "on" : "off") + "）"); return; }
                s.announce = a[1].equalsIgnoreCase("on");
                out.add("切换提示 " + (s.announce ? "开" : "关"));
            }
            case "reset" -> {
                s.resetTransform();
                if (player != null && player.clipCount() > 0) {
                    player.setMode(AnimationPlayer.Mode.PLAYLIST);
                    player.setSpeed(1f);
                    player.setFadeSeconds(0.2f);
                    player.setPaused(false);
                    player.play(0);
                }
                out.add("已恢复默认：顺序循环、1x、从第 1 个动画开始");
            }
            default -> out.add("未知指令 '" + cmd + "'，输入 /tv help 查看列表");
        }
    }

    private void help(List<String> out) {
        out.add("/tv status | list | play <序号|名称> | next | prev | restart");
        out.add("/tv pause | resume | seek <秒> | speed <x> | fade <秒> | mode <playlist|loop|once>");
        out.add("/tv pose <anim|rest> | scale <x> | yaw <度> | offset <x y z> | here");
        out.add("/tv light <方块> <天空> | emissive <x> | blend <on|off> | layers <n> | announce <on|off> | reset");
    }

    private void status(List<String> out) {
        if (player != null && player.clipCount() > 0) {
            int i = player.index();
            out.add("动画 [" + (i + 1) + "/" + player.clipCount() + "] " + player.shortName(i) + "  "
                    + fmt(player.time()) + "/" + fmt(player.duration()) + "s");
            out.add("模式 " + player.mode() + "  速度 " + fmt(player.speed()) + "x  淡入淡出 " + fmt(player.fadeSeconds())
                    + "s  已循环 " + player.cycles() + " 轮  "
                    + (player.paused() ? "【暂停】" : player.finished() ? "【已播完】" : "播放中")
                    + (s.restPose ? "  【静息姿态】" : ""));
        } else {
            out.add("没有动画");
        }
        out.add("缩放 " + fmt(s.scale) + "  朝向偏移 " + fmt(s.yawOffsetDeg) + "°  位置偏移 " + fmt(s.offsetX) + " "
                + fmt(s.offsetY) + " " + fmt(s.offsetZ) + "  光照 " + fmt(s.blockLight) + "/" + fmt(s.skyLight)
                + "  自发光 x" + fmt(s.emissiveMul));
        if (modelInfo != null) {
            out.add(modelInfo.get());
        }
    }

    private String clipLabel(int i) {
        return "[" + (i + 1) + "/" + player.clipCount() + "] " + player.shortName(i) + " (" + fmt(player.clipDuration(i)) + "s)";
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static String fmt(float v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
