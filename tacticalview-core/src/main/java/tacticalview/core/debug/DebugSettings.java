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
    /**
     * 半透明通道是否写深度（默认 true）。
     *
     * <p>true：每个像素只保留最前面那一层半透明——画面最稳，不闪、不出三角块，但被它挡住的东西
     * （身后的腿、之后才画的云）透不出来。
     * <p>false：只做深度测试、不写深度——后面的东西都能透出来，但同一像素会叠多层，
     * 层数随姿态变 → 亮暗跳变。留成开关方便对比两种画面。
     */
    public volatile boolean blendDepthWrite = true;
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
        blendDepthWrite = true;
    }

    public float defaultScale() { return defaultScale; }
    public float defaultYawDeg() { return defaultYawDeg; }
}
