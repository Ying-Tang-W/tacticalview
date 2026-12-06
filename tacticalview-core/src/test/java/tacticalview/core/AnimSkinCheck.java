package tacticalview.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tacticalview.core.anim.AnimationPlayer;
import tacticalview.core.anim.Animator;
import tacticalview.core.anim.Pose;
import tacticalview.core.anim.Skinner;
import tacticalview.core.debug.DebugConsole;
import tacticalview.core.debug.DebugSettings;
import tacticalview.core.gltf.GltfLoader;
import tacticalview.core.gltf.GltfModel;
import tacticalview.core.math.Mat4;
import tacticalview.core.mesh.SkinnedMesh;
import tacticalview.core.mesh.SkinnedMeshBaker;
import tacticalview.core.mesh.SkinnedModel;

/**
 * 动画播放器 / 调试指令 / 蒙皮烘焙的零依赖自检。
 *   java -cp out tacticalview.core.AnimSkinCheck [模型.glb]
 * 不带参数只跑合成数据部分；带 glb 路径时还会对真实模型做蒙皮对照。
 */
public final class AnimSkinCheck {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + msg);
    }

    public static void main(String[] args) throws Exception {
        testPlayerSynthetic();
        testConsoleSynthetic();
        if (args.length > 0) {
            testRealModel(GltfLoader.loadGlb(Files.readAllBytes(Path.of(args[0]))));
        }
        System.out.println("AnimSkinCheck OK (" + checks + " checks)");
    }

    /** 1 个节点、3 个片段（1s / 2s / 0.5s），名字带公共前缀。 */
    private static GltfModel synthetic() {
        GltfModel m = new GltfModel();
        m.nodes.add(new GltfModel.Node());
        m.rootNodes.add(0);
        float[] durs = {1f, 2f, 0.5f};
        String[] names = {"Hero_Alpha", "Hero_Beta", "Hero_Gamma"};
        for (int i = 0; i < 3; i++) {
            GltfModel.Animation a = new GltfModel.Animation();
            a.name = names[i];
            a.duration = durs[i];
            GltfModel.Channel c = new GltfModel.Channel();
            c.node = 0;
            c.path = "translation";
            c.sampler = new GltfModel.Sampler();
            c.sampler.times = new float[] {0f, durs[i]};
            c.sampler.values = new float[] {0, 0, 0, i + 1, 0, 0};
            a.channels.add(c);
            m.animations.add(a);
        }
        return m;
    }

    private static void testPlayerSynthetic() {
        AnimationPlayer p = new AnimationPlayer(synthetic());
        check(p.clipCount() == 3 && p.index() == 0, "starts at first clip");
        check(p.mode() == AnimationPlayer.Mode.PLAYLIST, "default mode is PLAYLIST");
        check(p.shortName(0).equals("Alpha") && p.shortName(2).equals("Gamma"), "short names strip common prefix");

        List<Integer> seen = new ArrayList<>();
        p.setListener((i, c) -> seen.add(i));
        seen.clear();
        float t = 0;
        for (int k = 0; k < 800; k++) { // 8 秒 = 2 整轮 (3.5s) + 1s
            p.update(0.01f);
            t += 0.01f;
        }
        check(seen.size() >= 6 && seen.get(0) == 1 && seen.get(1) == 2 && seen.get(2) == 0
                && seen.get(3) == 1 && seen.get(4) == 2 && seen.get(5) == 0, "order 1,2,0,1,2,0 : " + seen);
        check(p.cycles() == 2, "two full cycles, got " + p.cycles());

        // 淡入淡出：切换后刚开始时，姿态在上一个片段末帧与新片段首帧之间
        AnimationPlayer q = new AnimationPlayer(synthetic());
        q.update(1.0f + 0.05f); // 跨过 clip0 末尾 0.05s
        check(q.index() == 1 && q.fading(), "crossfading into clip 1");
        float x = q.pose().t[0];
        check(x > 0f && x < 1.2f, "blended translation is between clips: " + x);
        q.update(0.5f);
        check(!q.fading(), "fade finished");

        // 暂停 / 速度 / seek / 模式
        AnimationPlayer r = new AnimationPlayer(synthetic());
        r.setPaused(true);
        r.update(5f);
        check(r.time() == 0f && r.index() == 0, "paused does not advance");
        r.setPaused(false);
        r.setSpeed(2f);
        r.update(0.25f);
        check(Math.abs(r.time() - 0.5f) < 1e-5f, "speed 2x: " + r.time());
        r.seek(0.9f);
        check(Math.abs(r.time() - 0.9f) < 1e-5f, "seek");
        r.setMode(AnimationPlayer.Mode.LOOP);
        r.setSpeed(1f);
        r.update(0.3f);
        check(r.index() == 0 && Math.abs(r.time() - 0.2f) < 1e-4f, "LOOP wraps same clip: " + r.time());
        r.setMode(AnimationPlayer.Mode.ONCE);
        r.update(5f);
        check(r.finished() && r.time() == r.duration() && r.index() == 0, "ONCE stops at the end");
        long v = r.version();
        r.update(1f);
        check(r.version() == v, "finished player stops bumping version");
        r.setMode(AnimationPlayer.Mode.PLAYLIST);
        r.update(0.1f);
        check(!r.finished() && r.time() > 0.0f, "back to playlist resumes");

        // 查找
        check(r.find("beta").equals(List.of(1)), "find short name");
        check(r.find("Hero_Gamma").equals(List.of(2)), "find full name");
        check(r.find("Hero").size() == 3, "ambiguous find returns all");
        check(r.find("nothing").isEmpty(), "find none");
        check(!r.play(9) && r.play(2) && r.index() == 2, "play bounds");
    }

    private static void testConsoleSynthetic() {
        AnimationPlayer p = new AnimationPlayer(synthetic());
        DebugSettings s = new DebugSettings();
        s.setDefaults(1.35f, -20f);
        DebugConsole c = new DebugConsole(p, s, () -> "model info");

        check(c.execute("").size() >= 3 && c.execute("status").get(0).contains("[1/3]"), "status");
        check(c.execute("list").size() == 3 && c.execute("list").get(0).startsWith("▶"), "list marks current");
        check(c.execute("play 2").get(0).contains("Beta") && p.index() == 1, "play by 1-based number");
        check(c.execute("play gamma").get(0).contains("Gamma") && p.index() == 2, "play by name");
        check(c.execute("play hero").get(0).contains("不唯一"), "ambiguous name reported");
        check(c.execute("play 99").get(0).contains("找不到"), "bad index reported");
        c.execute("next");
        check(p.index() == 0, "next wraps to first");
        c.execute("prev");
        check(p.index() == 2, "prev wraps to last");
        c.execute("pause");
        check(p.paused(), "pause");
        c.execute("resume");
        check(!p.paused(), "resume");
        c.execute("speed 0.5");
        check(p.speed() == 0.5f, "speed");
        c.execute("mode loop");
        check(p.mode() == AnimationPlayer.Mode.LOOP, "mode loop");
        c.execute("mode once");
        check(p.mode() == AnimationPlayer.Mode.ONCE, "mode once");
        check(c.execute("mode xyz").get(0).contains("playlist"), "bad mode message");
        c.execute("fade 0.5");
        check(p.fadeSeconds() == 0.5f, "fade");
        c.execute("seek 0.1");
        check(Math.abs(p.time() - 0.1f) < 1e-5f, "seek");

        c.execute("scale 2");
        c.execute("yaw 33");
        c.execute("offset 1 2 3");
        c.execute("light 5 7");
        c.execute("emissive 3");
        c.execute("pose rest");
        c.execute("announce on");
        check(s.scale == 2f && s.yawOffsetDeg == 33f && s.offsetX == 1f && s.offsetY == 2f && s.offsetZ == 3f
                && s.blockLight == 5f && s.skyLight == 7f && s.emissiveMul == 3f && s.restPose && s.announce, "settings applied");
        c.execute("scale 9999");
        check(s.scale == 20f, "scale clamped");
        check(c.execute("scale abc").get(0).contains("不是有效数字"), "bad number message");
        check(c.execute("offset 1 2").get(0).contains("用法"), "usage message");
        c.execute("reset");
        check(s.scale == 1.35f && s.yawOffsetDeg == -20f && !s.restPose && p.index() == 0
                && p.mode() == AnimationPlayer.Mode.PLAYLIST && p.speed() == 1f, "reset restores defaults");
        int[] called = {0};
        s.onReanchor = () -> called[0]++;
        c.execute("here");
        check(called[0] == 1, "here calls reanchor");
        check(c.execute("bogus").get(0).contains("未知指令"), "unknown command");
        check(new DebugConsole(null, s, null).execute("next").get(0).contains("没有动画"), "no-animation model");
        for (String cmd : DebugConsole.COMMANDS) {
            check(!c.execute(cmd).isEmpty(), "command '" + cmd + "' returns output");
        }
    }

    private static void testRealModel(GltfModel g) {
        SkinnedModel sm = SkinnedMeshBaker.bake(g);
        int tris = 0, verts = 0;
        for (GltfModel.Node n : g.nodes) {
            if (n.mesh >= 0) for (GltfModel.Primitive p : g.meshes.get(n.mesh).primitives) {
                tris += p.triangleCount();
                verts += p.vertexCount();
            }
        }
        check(sm.triangleCount() == tris && sm.vertexCount() == verts, "baked totals match: " + sm.triangleCount() + "/" + tris);
        check(sm.paletteSize() >= g.skins.get(0).joints.length, "palette covers skin joints");
        System.out.printf("model: %d parts, %d verts, %d tris, palette %d, restMinY=%.3f pivot=(%.3f,%.3f) '%s'%n",
                sm.meshes.size(), verts, tris, sm.paletteSize(), sm.restMinY, sm.pivotX, sm.pivotZ, sm.pivotName);

        Animator an = new Animator(g);
        float[] pal = sm.newPalette(), npal = sm.newNormalPalette();
        AnimationPlayer player = new AnimationPlayer(g);
        float[] times = {0f, 1.3f, 3.3f};
        double worst = 0;
        long skinNanos = 0;
        int skinRuns = 0;
        for (int ai = -1; ai < g.animations.size(); ai++) {
            for (float t : times) {
                Pose pose = an.restPose();
                if (ai >= 0) {
                    GltfModel.Animation anim = g.animations.get(ai);
                    an.sample(anim, Math.min(t, anim.duration), false, pose);
                }
                Mat4[] w = an.computeWorld(pose);
                sm.computePalette(w, pal, npal);
                long t0 = System.nanoTime();
                for (SkinnedMesh m : sm.meshes) m.skin(pal, npal);
                skinNanos += System.nanoTime() - t0;
                skinRuns++;
                // 参照：核心库现有的 Skinner（逐节点 jointMatrices，再乘节点世界矩阵）
                float[] tmp = new float[3];
                for (int ni = 0; ni < g.nodes.size(); ni++) {
                    GltfModel.Node n = g.nodes.get(ni);
                    if (n.mesh < 0) continue;
                    Mat4[] jm = an.jointMatrices(g.skins.get(n.skin), ni, w);
                    for (GltfModel.Primitive p : g.meshes.get(n.mesh).primitives) {
                        float[] ref = new float[p.positions.length];
                        Skinner.skinPositions(p, jm, ref);
                        SkinnedMesh mine = null;
                        for (SkinnedMesh m : sm.meshes) if (m.material == p.material) mine = m;
                        // 在合并后的网格里定位该图元：顶点位置+权重逐个比对代价太高，改用统计：整体包围盒
                        for (int v = 0; v < ref.length; v += 3) {
                            w[ni].transformPoint(ref[v], ref[v + 1], ref[v + 2], tmp, 0);
                            ref[v] = tmp[0]; ref[v + 1] = tmp[1]; ref[v + 2] = tmp[2];
                        }
                        check(mine != null, "material part exists");
                        worst = Math.max(worst, compareToSubset(mine, p, ref, g, ni));
                    }
                }
                for (SkinnedMesh m : sm.meshes) {
                    for (int v = 0; v < m.vertexCount(); v++) {
                        int o = v * 12;
                        float nl = (float) Math.sqrt(m.vertexData[o + 3] * m.vertexData[o + 3]
                                + m.vertexData[o + 4] * m.vertexData[o + 4] + m.vertexData[o + 5] * m.vertexData[o + 5]);
                        if (Math.abs(nl - 1f) > 1e-3f || Float.isNaN(m.vertexData[o])) {
                            check(false, "normal not unit / NaN at vertex " + v + " in material " + m.material);
                        }
                    }
                }
            }
        }
        check(worst < 1e-3, "GPU-path skinning equals reference Skinner, worst error " + worst);
        System.out.printf("skinning matches reference (worst error %.2e); CPU skin %.2f ms / full model%n",
                worst, skinNanos / 1e6 / skinRuns);

        // 默认顺序：按文件里的顺序走一整圈，再回到第一个
        List<Integer> order = new ArrayList<>();
        player.setListener((i, c) -> order.add(i));
        order.clear();
        float total = 0;
        for (int i = 0; i < g.animations.size(); i++) total += g.animations.get(i).duration;
        for (float t = 0; t < total + 1f; t += 1f / 60f) player.update(1f / 60f);
        StringBuilder expect = new StringBuilder();
        for (int i = 1; i < g.animations.size(); i++) expect.append(i).append(',');
        expect.append(0);
        StringBuilder got = new StringBuilder();
        for (int i = 0; i < Math.min(order.size(), g.animations.size()); i++) got.append(order.get(i)).append(i + 1 < Math.min(order.size(), g.animations.size()) ? "," : "");
        check(got.toString().equals(expect.toString()), "real model plays in file order and wraps: " + got + " vs " + expect);
        check(player.cycles() >= 1, "completed a cycle");
        System.out.println("playlist order OK: " + got + "  (clips: " + g.animations.size() + ", full cycle " + String.format("%.1f", total) + "s)");
    }

    /** 在合并后的网格里按顶点位置找到该图元对应的区段并比较；返回最大误差。 */
    private static double compareToSubset(SkinnedMesh mine, GltfModel.Primitive p, float[] refWorld, GltfModel g, int ni) {
        // 合并顺序 = 节点下标顺序，同材质图元依次拼接：累加前面同材质图元的顶点数即可得到起点
        int start = 0;
        outer:
        for (int i = 0; i < g.nodes.size(); i++) {
            GltfModel.Node n = g.nodes.get(i);
            if (n.mesh < 0) continue;
            for (GltfModel.Primitive q : g.meshes.get(n.mesh).primitives) {
                if (q == p) break outer;
                if (q.material == p.material && q.indices.length > 0) start += q.vertexCount();
            }
        }
        double worst = 0;
        for (int v = 0; v < p.vertexCount(); v++) {
            for (int k = 0; k < 3; k++) {
                worst = Math.max(worst, Math.abs(mine.vertexData[(start + v) * 12 + k] - refWorld[v * 3 + k]));
            }
        }
        return worst;
    }
}
