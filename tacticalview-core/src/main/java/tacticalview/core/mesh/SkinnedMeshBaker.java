package tacticalview.core.mesh;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tacticalview.core.anim.Animator;
import tacticalview.core.anim.Pose;
import tacticalview.core.gltf.GltfModel;
import tacticalview.core.math.Mat4;
import tacticalview.core.retarget.BoneNames;

/**
 * 把 GLB 里的网格烘焙成"按材质合并的蒙皮网格"。和 {@link StaticMeshBaker} 的区别：
 * 顶点保持绑定姿态、保留关节/权重，由 {@link SkinnedMesh#skin} 每帧重新蒙皮。
 * 没有蒙皮的图元（或权重全 0 的顶点）以 100% 权重绑到它自己的节点上，跟着节点动画走。
 */
public final class SkinnedMeshBaker {
    private SkinnedMeshBaker() {}

    private static final class Group {
        final List<float[]> pos = new ArrayList<>(), nor = new ArrayList<>(), uv = new ArrayList<>(), wts = new ArrayList<>();
        final List<int[]> idx = new ArrayList<>(), jts = new ArrayList<>();
        int total;
    }

    public static SkinnedModel bake(GltfModel model) {
        List<Integer> palNode = new ArrayList<>();
        List<float[]> palIbm = new ArrayList<>();
        int[] skinOffset = new int[model.skins.size()];
        for (int s = 0; s < skinOffset.length; s++) {
            skinOffset[s] = palNode.size();
            GltfModel.Skin sk = model.skins.get(s);
            for (int j = 0; j < sk.joints.length; j++) {
                palNode.add(sk.joints[j]);
                palIbm.add(j < sk.inverseBind.length ? sk.inverseBind[j] : null);
            }
        }
        Map<Integer, Integer> rigid = new HashMap<>();
        Map<Integer, Group> groups = new LinkedHashMap<>();

        for (int ni = 0; ni < model.nodes.size(); ni++) {
            GltfModel.Node node = model.nodes.get(ni);
            if (node.mesh < 0) {
                continue;
            }
            for (GltfModel.Primitive p : model.meshes.get(node.mesh).primitives) {
                if (p.indices.length == 0) {
                    continue;
                }
                Group g = groups.computeIfAbsent(p.material, k -> new Group());
                int n = p.vertexCount();
                boolean skinned = node.skin >= 0 && node.skin < skinOffset.length && p.joints != null && p.weights != null;
                int jointCount = skinned ? model.skins.get(node.skin).joints.length : 0;
                int[] jj = new int[n * 4];
                float[] ww = new float[n * 4];
                for (int v = 0; v < n; v++) {
                    float sum = 0;
                    if (skinned) {
                        for (int k = 0; k < 4; k++) {
                            int j = p.joints[v * 4 + k];
                            float w = p.weights[v * 4 + k];
                            if (j < 0 || j >= jointCount || w <= 0f) {
                                w = 0f;
                            }
                            ww[v * 4 + k] = w;
                            sum += w;
                        }
                    }
                    if (sum <= 1e-6f) {
                        int ri = rigid.computeIfAbsent(ni, key -> {
                            palNode.add(key);
                            palIbm.add(null);
                            return palNode.size() - 1;
                        });
                        for (int k = 0; k < 4; k++) {
                            jj[v * 4 + k] = 0;
                            ww[v * 4 + k] = 0f;
                        }
                        jj[v * 4] = ri;
                        ww[v * 4] = 1f;
                    } else {
                        int off = skinOffset[node.skin];
                        for (int k = 0; k < 4; k++) {
                            float w = ww[v * 4 + k] / sum;
                            ww[v * 4 + k] = w;
                            jj[v * 4 + k] = w > 0f ? off + p.joints[v * 4 + k] : 0;
                        }
                    }
                }
                float[] nn = p.normals;
                if (nn == null) {
                    nn = new float[n * 3];
                    for (int v = 0; v < n; v++) {
                        nn[v * 3 + 1] = 1f;
                    }
                }
                int[] ii = new int[p.indices.length];
                for (int i = 0; i < ii.length; i++) {
                    ii[i] = p.indices[i] + g.total;
                }
                g.pos.add(p.positions);
                g.nor.add(nn);
                g.uv.add(p.uvs != null ? p.uvs : new float[n * 2]);
                g.jts.add(jj);
                g.wts.add(ww);
                g.idx.add(ii);
                g.total += n;
            }
        }
        if (groups.isEmpty()) {
            throw new IllegalArgumentException("No mesh found");
        }

        List<SkinnedMesh> meshes = new ArrayList<>();
        for (Map.Entry<Integer, Group> e : groups.entrySet()) {
            Group g = e.getValue();
            float[] P = concatF(g.pos, g.total * 3);
            float[] N = concatF(g.nor, g.total * 3);
            float[] U = concatF(g.uv, g.total * 2);
            float[] W = concatF(g.wts, g.total * 4);
            int[] J = concatI(g.jts, g.total * 4);
            int idxLen = 0;
            for (int[] a : g.idx) idxLen += a.length;
            int[] I = concatI(g.idx, idxLen);
            float[] T = StaticMeshBaker.tangents(P, N, U, I);
            meshes.add(new SkinnedMesh(P, N, U, T, J, W, I, e.getKey()));
        }

        int[] nodes = new int[palNode.size()];
        for (int i = 0; i < nodes.length; i++) {
            nodes[i] = palNode.get(i);
        }
        SkinnedModel sm = new SkinnedModel(meshes, nodes, palIbm.toArray(new float[0][]));
        measureRest(model, sm);
        return sm;
    }

    /** 用静息姿态蒙皮一次，量出脚底高度和水平枢轴。 */
    private static void measureRest(GltfModel model, SkinnedModel sm) {
        Animator an = new Animator(model);
        Pose rest = an.restPose();
        Mat4[] world = an.computeWorld(rest);
        float[] pal = sm.newPalette();
        float[] npal = sm.newNormalPalette();
        sm.computePalette(world, pal, npal);
        float minY = Float.MAX_VALUE;
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (SkinnedMesh m : sm.meshes) {
            m.skin(pal, npal);
            minY = Math.min(minY, m.bounds[1]);
            minX = Math.min(minX, m.bounds[0]);
            maxX = Math.max(maxX, m.bounds[3]);
            minZ = Math.min(minZ, m.bounds[2]);
            maxZ = Math.max(maxZ, m.bounds[5]);
        }
        sm.restMinY = minY == Float.MAX_VALUE ? 0f : minY;
        sm.pivotX = (minX + maxX) * 0.5f;
        sm.pivotZ = (minZ + maxZ) * 0.5f;
        for (int i = 0; i < model.nodes.size(); i++) {
            String norm = BoneNames.normalize(model.nodes.get(i).name);
            if (norm.contains("pelvis") || norm.endsWith("hips") || norm.equals("hip")) {
                sm.pivotX = world[i].m[12];
                sm.pivotZ = world[i].m[14];
                sm.pivotName = model.nodes.get(i).name;
                break;
            }
        }
    }

    private static float[] concatF(List<float[]> parts, int len) {
        float[] out = new float[len];
        int o = 0;
        for (float[] a : parts) {
            System.arraycopy(a, 0, out, o, a.length);
            o += a.length;
        }
        return out;
    }

    private static int[] concatI(List<int[]> parts, int len) {
        int[] out = new int[len];
        int o = 0;
        for (int[] a : parts) {
            System.arraycopy(a, 0, out, o, a.length);
            o += a.length;
        }
        return out;
    }
}
