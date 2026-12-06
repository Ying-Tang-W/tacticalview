package tacticalview.core.anim;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tacticalview.core.gltf.GltfModel;

/**
 * 动画播放器：默认按 GLB 里的顺序依次播放每个片段，播完最后一个回到第一个，无限重复（PLAYLIST）。
 * 片段切换时做一小段交叉淡入淡出，避免姿势突变。
 *
 * 只负责"时间线 + 当前姿态"，不碰渲染；所有调试指令最终都落在这个类的方法上。
 * 非线程安全：update() 与控制方法请在同一线程调用。
 */
public final class AnimationPlayer {
    public enum Mode {
        /** 按顺序播完一个接下一个，循环往复（默认）。 */
        PLAYLIST,
        /** 只循环当前片段。 */
        LOOP,
        /** 当前片段播一遍后停在最后一帧。 */
        ONCE
    }

    public interface Listener {
        void onClipStarted(int index, GltfModel.Animation clip);
    }

    private final GltfModel model;
    private final Animator animator;
    private final List<GltfModel.Animation> clips;
    private final Pose poseCur, posePrev, poseOut;
    private final int shortPrefix;
    private Listener listener;

    private int index;
    private float time;
    private int prevIndex = -1;
    private float prevTime;
    private float fadeElapsed;
    private float fadeSeconds = 0.2f;
    private float speed = 1f;
    private boolean paused;
    private boolean finished;
    private Mode mode = Mode.PLAYLIST;
    private int cycles;
    private long version = 1;

    public AnimationPlayer(GltfModel model) {
        this.model = model;
        this.animator = new Animator(model);
        this.clips = new ArrayList<>(model.animations);
        this.poseCur = Pose.rest(model);
        this.posePrev = Pose.rest(model);
        this.poseOut = Pose.rest(model);
        this.shortPrefix = commonPrefixLength();
    }

    // ------------------------------------------------------------ 查询

    public int clipCount() { return clips.size(); }
    public int index() { return index; }
    public float time() { return time; }
    public Mode mode() { return mode; }
    public float speed() { return speed; }
    public boolean paused() { return paused; }
    public boolean finished() { return finished; }
    public float fadeSeconds() { return fadeSeconds; }
    public int cycles() { return cycles; }
    public boolean fading() { return prevIndex >= 0 && fadeElapsed < fadeSeconds; }
    /** 每次姿态可能改变就 +1；渲染器据此决定要不要重新蒙皮。 */
    public long version() { return version; }

    public float duration() {
        return clips.isEmpty() ? 0f : clipDuration(index);
    }

    public float clipDuration(int i) {
        return clips.get(i).duration;
    }

    public String clipName(int i) {
        return clips.get(i).name;
    }

    /** 去掉所有片段共有的前缀（例如 "15213_Hero_"），只剩 Action1 / Come_FS01 ... */
    public String shortName(int i) {
        String n = clips.get(i).name;
        return shortPrefix > 0 && shortPrefix < n.length() ? n.substring(shortPrefix) : n;
    }

    /** 按序号之外的方式查找：全名/短名完全相等优先，其次后缀，其次包含（都不分大小写）。可能返回多个。 */
    public List<Integer> find(String query) {
        String q = query.toLowerCase(Locale.ROOT);
        List<Integer> exact = new ArrayList<>(), suffix = new ArrayList<>(), contains = new ArrayList<>();
        for (int i = 0; i < clips.size(); i++) {
            String full = clips.get(i).name.toLowerCase(Locale.ROOT);
            String shrt = shortName(i).toLowerCase(Locale.ROOT);
            if (full.equals(q) || shrt.equals(q)) exact.add(i);
            else if (full.endsWith(q)) suffix.add(i);
            else if (full.contains(q)) contains.add(i);
        }
        if (!exact.isEmpty()) return exact;
        if (!suffix.isEmpty()) return suffix;
        return contains;
    }

    public void setListener(Listener l) {
        this.listener = l;
        if (l != null && !clips.isEmpty()) {
            l.onClipStarted(index, clips.get(index));
        }
    }

    // ------------------------------------------------------------ 控制

    public boolean play(int i) {
        if (i < 0 || i >= clips.size()) {
            return false;
        }
        beginClip(i, 0f, true);
        version++;
        return true;
    }

    public void next() {
        if (!clips.isEmpty()) play((index + 1) % clips.size());
    }

    public void prev() {
        if (!clips.isEmpty()) play((index - 1 + clips.size()) % clips.size());
    }

    public void restart() {
        if (clips.isEmpty()) return;
        beginClip(index, 0f, false);
        version++;
    }

    public void seek(float seconds) {
        if (clips.isEmpty()) return;
        time = Math.max(0f, Math.min(seconds, duration()));
        prevIndex = -1;
        finished = mode == Mode.ONCE && time >= duration();
        version++;
    }

    public void setPaused(boolean p) { paused = p; version++; }
    public void setSpeed(float s) { speed = Math.max(0f, Math.min(s, 16f)); version++; }
    public void setFadeSeconds(float s) { fadeSeconds = Math.max(0f, Math.min(s, 5f)); version++; }

    public void setMode(Mode m) {
        mode = m;
        if (m != Mode.ONCE) {
            finished = false;
        }
        version++;
    }

    // ------------------------------------------------------------ 推进

    /** @param dt 真实经过的秒数（调用方自行限制过大的值）。 */
    public void update(float dt) {
        if (clips.isEmpty() || paused || dt <= 0f) {
            return;
        }
        float d = dt * speed;
        if (d <= 0f) {
            return;
        }
        if (prevIndex >= 0) {
            prevTime = Math.min(prevTime + d, clipDuration(prevIndex));
            fadeElapsed += d;
            if (fadeElapsed >= fadeSeconds) {
                prevIndex = -1;
            }
            version++;
        }
        if (finished) {
            return;
        }
        time += d;
        int guard = clips.size() + 2;
        while (guard-- > 0 && time >= duration()) {
            float dur = duration();
            if (mode == Mode.LOOP || (mode == Mode.PLAYLIST && clips.size() == 1)) {
                if (dur <= 1e-4f) {
                    time = 0f;
                    break;
                }
                time -= dur * (float) Math.floor(time / dur);
                if (mode == Mode.PLAYLIST) cycles++;
            } else if (mode == Mode.PLAYLIST) {
                float carry = time - dur;
                int nxt = (index + 1) % clips.size();
                if (nxt == 0) cycles++;
                beginClip(nxt, carry, true);
            } else {
                time = dur;
                finished = true;
                break;
            }
        }
        version++;
    }

    private void beginClip(int idx, float startTime, boolean blend) {
        if (blend && fadeSeconds > 0f) {
            prevIndex = index;
            prevTime = Math.min(time, clipDuration(index));
            fadeElapsed = Math.max(0f, startTime);
        } else {
            prevIndex = -1;
        }
        index = idx;
        time = startTime;
        finished = false;
        if (listener != null) {
            listener.onClipStarted(idx, clips.get(idx));
        }
    }

    // ------------------------------------------------------------ 姿态

    /** 当前时刻的姿态（含淡入淡出）。返回内部复用的对象，下次调用前用完即可。 */
    public Pose pose() {
        if (clips.isEmpty()) {
            poseOut.reset(model);
            return poseOut;
        }
        sample(poseCur, index, time);
        if (fading()) {
            sample(posePrev, prevIndex, prevTime);
            float x = Math.max(0f, Math.min(1f, fadeElapsed / fadeSeconds));
            Animator.blend(posePrev, poseCur, x * x * (3f - 2f * x), poseOut);
            return poseOut;
        }
        return poseCur;
    }

    private void sample(Pose p, int clip, float t) {
        p.reset(model);
        animator.sample(clips.get(clip), t, false, p);
    }

    private int commonPrefixLength() {
        if (clips.size() < 2) {
            return 0;
        }
        String first = clips.get(0).name;
        int len = first.length();
        for (GltfModel.Animation a : clips) {
            int k = 0;
            while (k < len && k < a.name.length() && first.charAt(k) == a.name.charAt(k)) k++;
            len = k;
        }
        int cut = first.substring(0, len).lastIndexOf('_');
        return cut < 0 ? 0 : cut + 1;
    }
}
