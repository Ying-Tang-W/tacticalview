package tacticalview.core.debug;

/** 渲染器每帧读取、调试指令随时修改的运行时参数。字段都是 volatile，指令线程和渲染线程不必加锁。 */
public final class DebugSettings {
    public volatile float scale = 1f;
    public volatile float yawOffsetDeg = 0f;
    public volatile float offsetX, offsetY, offsetZ;
    /** 方块光 / 天空光，0..15（和原版光照等级一致）。 */
    public volatile float blockLight = 0f, skyLight = 15f;
    /** 全局自发光倍率，乘在材质自带的 emissive_strength 上。 */
    public volatile float emissiveMul = 1f;
    /** true = 不播动画，显示绑定/静息姿态。 */
    public volatile boolean restPose = false;
    /** false = 不画半透明部分（调试用）。 */
    public volatile boolean blendPass = true;
    /** 半透明部分按深度分的层数：越大顺序越准，但绘制段数越多。 */
    public volatile int blendLayers = 48;
    /** true = 每次切换片段时在聊天栏提示。 */
    public volatile boolean announce = false;
    /** /tv here：把模型重新放到玩家面前。由渲染层赋值。 */
    public volatile Runnable onReanchor;

    private float defaultScale = 1f, defaultYawDeg = 0f;

    public void setDefaults(float scale, float yawOffsetDeg) {
        this.defaultScale = scale;
        this.defaultYawDeg = yawOffsetDeg;
        resetTransform();
    }

    public void resetTransform() {
        scale = defaultScale;
        yawOffsetDeg = defaultYawDeg;
        offsetX = offsetY = offsetZ = 0f;
        blockLight = 0f;
        skyLight = 15f;
        emissiveMul = 1f;
        restPose = false;
        blendPass = true;
        blendLayers = 48;
    }

    public float defaultScale() { return defaultScale; }
    public float defaultYawDeg() { return defaultYawDeg; }
}
