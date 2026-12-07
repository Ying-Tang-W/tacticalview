package tacticalview.fabric.debug;

import java.io.File;
import java.util.function.Consumer;

import com.mojang.blaze3d.platform.NativeImage;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

import tacticalview.core.anim.AnimationPlayer;
import tacticalview.core.debug.DebugSettings;
import tacticalview.fabric.TacticalViewClient;
import tacticalview.fabric.render.PbrModelRenderer;

/**
 * 连续截图 + 系统属性驱动的自动测试。只给开发用：不设 {@code -Dtv.test.*} 时完全不做事。
 *
 * <pre>
 *   tv.test.clip       从 1 开始的动画序号，默认 7（Idleshow）
 *   tv.test.speed      播放速度倍率，默认 1
 *   tv.test.scale      模型缩放，0 = 用模型默认
 *   tv.test.blenddepth 半透明是否写深度 on/off，默认 on
 *   tv.test.shots      截几张，默认 6
 *   tv.test.interval   间隔多少 tick，默认 2
 *   tv.test.wait       进世界后等多少 tick 再开始，默认 80
 *   tv.test.quit       true = 截完自动关客户端，默认 true
 * </pre>
 */
public final class AutoTest {
    private static int remaining, interval = 2, countdown;
    private static int wait = -1;
    private static int quitAfter = -1;
    private static int shotIndex;

    private AutoTest() {}

    public static void register() {
        if (System.getProperty("tv.test.clip") != null) {
            wait = intProp("tv.test.wait", 80);
            TacticalViewClient.LOGGER.info("AUTOTEST armed: clip={} speed={} blenddepth={} shots={}",
                    intProp("tv.test.clip", 7), floatProp("tv.test.speed", 1f),
                    boolProp("tv.test.blenddepth", true), intProp("tv.test.shots", 6));
        }
        ClientTickEvents.END_CLIENT_TICK.register(client -> tick());
    }

    /** /tv shots：手动连拍，用来在游戏里抓一段画面。 */
    public static void capture(int count, int intervalTicks) {
        remaining = count;
        interval = intervalTicks;
        countdown = 0;
        TacticalViewClient.LOGGER.info("Capture: {} frames, every {} ticks", count, intervalTicks);
    }

    private static void tick() {
        if (wait >= 0) {
            drive();
        }
        if (remaining > 0) {
            grabTick();
        } else if (quitAfter >= 0 && --quitAfter == 0) {
            quitAfter = -1;
            if (boolProp("tv.test.quit", true)) {
                TacticalViewClient.LOGGER.info("AUTOTEST finished, stopping the client");
                Minecraft.getInstance().stop();
            }
        }
    }

    /** 进世界后按属性把动画/开关设好，然后开始连拍。 */
    private static void drive() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        if (--wait > 0) {
            return;
        }
        wait = -1;
        // 雨滴每帧都在动，会把帧间差异测量彻底淹没；测画面稳定性时先关掉
        if (boolProp("tv.test.clearweather", true)) {
            mc.level.setRainLevel(0f);
            mc.level.setThunderLevel(0f);
        }
        PbrModelRenderer pbr = PbrModelRenderer.getInstance();
        DebugSettings s = pbr.settings();
        s.restPose = false;
        s.blockLight = 15f;
        s.skyLight = 15f;
        s.blendDepthWrite = boolProp("tv.test.blenddepth", true);
        float scale = floatProp("tv.test.scale", 0f);
        if (scale > 0f) {
            s.scale = scale;
        }
        AnimationPlayer player = pbr.player();
        if (player != null && player.clipCount() > 0) {
            int clip = Math.max(1, Math.min(player.clipCount(), intProp("tv.test.clip", 7)));
            player.setMode(AnimationPlayer.Mode.LOOP);
            player.setFadeSeconds(0f);
            player.setSpeed(floatProp("tv.test.speed", 1f));
            player.play(clip - 1);
            player.setPaused(false);
        }
        TacticalViewClient.LOGGER.info("AUTOTEST start: clip={} speed={} blenddepth={}",
                intProp("tv.test.clip", 7), floatProp("tv.test.speed", 1f), s.blendDepthWrite);
        capture(intProp("tv.test.shots", 6), intProp("tv.test.interval", 2));
    }

    private static void grabTick() {
        if (countdown-- > 0) {
            return;
        }
        countdown = interval;
        remaining--;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            remaining = 0;
            return;
        }
        File dir = new File(mc.gameDirectory, "screenshots");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            TacticalViewClient.LOGGER.warn("Cannot create {}", dir);
            remaining = 0;
            return;
        }
        int index = shotIndex++;
        Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), (Consumer<NativeImage>) image -> {
            try (NativeImage img = image) {
                img.writeToFile(new File(dir, String.format(java.util.Locale.ROOT, "tv_%03d.png", index)));
            } catch (Exception e) {
                TacticalViewClient.LOGGER.warn("Screenshot {} failed", index, e);
            }
        });
        if (remaining == 0) {
            quitAfter = intProp("tv.test.tail", 30);
            TacticalViewClient.LOGGER.info("Capture finished ({} frames)", shotIndex);
        }
    }

    private static int intProp(String key, int def) {
        try {
            return Integer.parseInt(System.getProperty(key, Integer.toString(def)).trim());
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static float floatProp(String key, float def) {
        try {
            return Float.parseFloat(System.getProperty(key, Float.toString(def)).trim());
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static boolean boolProp(String key, boolean def) {
        return Boolean.parseBoolean(System.getProperty(key, Boolean.toString(def)).trim());
    }
}
