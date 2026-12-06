package tacticalview.core.mesh;

import java.util.List;
import tacticalview.core.math.Mat4;

/**
 * 一个模型里所有蒙皮网格 + 它们共用的关节调色板。
 *
 * 调色板项 = 某个节点的世界矩阵 * 逆绑定矩阵；刚性（无蒙皮）网格用"节点世界矩阵"本身（逆绑定为单位阵）。
 * 按 glTF 规范，蒙皮网格自己所在节点的变换被忽略，所以结果直接就是模型空间坐标。
 */
public final class SkinnedModel {
    public final List<SkinnedMesh> meshes;
    private final int[] paletteNode;
    private final float[][] paletteInverseBind;

    /** 静息姿态下所有顶点的最低 Y：渲染时用来把脚底放到地面。 */
    public float restMinY;
    /** 水平对齐用的枢轴（静息姿态下骨盆/Hips 的 X、Z），找不到时取静息包围盒中心。 */
    public float pivotX, pivotZ;
    public String pivotName = "";

    SkinnedModel(List<SkinnedMesh> meshes, int[] paletteNode, float[][] paletteInverseBind) {
        this.meshes = meshes;
        this.paletteNode = paletteNode;
        this.paletteInverseBind = paletteInverseBind;
    }

    public int paletteSize() {
        return paletteNode.length;
    }

    public float[] newPalette() {
        return new float[paletteNode.length * 16];
    }

    public float[] newNormalPalette() {
        return new float[paletteNode.length * 9];
    }

    public int vertexCount() {
        int n = 0;
        for (SkinnedMesh m : meshes) {
            n += m.vertexCount();
        }
        return n;
    }

    public int triangleCount() {
        int n = 0;
        for (SkinnedMesh m : meshes) {
            n += m.triangleCount();
        }
        return n;
    }

    /** 由所有节点的世界矩阵（Animator.computeWorld 的结果）算出调色板与法线调色板。 */
    public void computePalette(Mat4[] world, float[] palette, float[] normalPalette) {
        for (int i = 0; i < paletteNode.length; i++) {
            float[] a = world[paletteNode[i]].m;
            float[] b = paletteInverseBind[i];
            int o = i * 16;
            if (b == null) {
                System.arraycopy(a, 0, palette, o, 16);
            } else {
                for (int col = 0; col < 4; col++) {
                    for (int row = 0; row < 4; row++) {
                        float sum = 0;
                        for (int k = 0; k < 4; k++) {
                            sum += a[k * 4 + row] * b[col * 4 + k];
                        }
                        palette[o + col * 4 + row] = sum;
                    }
                }
            }
            normalMatrix(palette, o, normalPalette, i * 9);
        }
    }

    /** 3x3 逆转置：列 = (c1×c2, c2×c0, c0×c1) / det。矩阵退化时退回矩阵本身的 3x3。 */
    private static void normalMatrix(float[] p, int o, float[] out, int q) {
        float c0x = p[o], c0y = p[o + 1], c0z = p[o + 2];
        float c1x = p[o + 4], c1y = p[o + 5], c1z = p[o + 6];
        float c2x = p[o + 8], c2y = p[o + 9], c2z = p[o + 10];
        float ax = c1y * c2z - c1z * c2y, ay = c1z * c2x - c1x * c2z, az = c1x * c2y - c1y * c2x;
        float bx = c2y * c0z - c2z * c0y, by = c2z * c0x - c2x * c0z, bz = c2x * c0y - c2y * c0x;
        float cx = c0y * c1z - c0z * c1y, cy = c0z * c1x - c0x * c1z, cz = c0x * c1y - c0y * c1x;
        float det = c0x * ax + c0y * ay + c0z * az;
        if (Math.abs(det) < 1e-10f) {
            out[q] = c0x; out[q + 1] = c0y; out[q + 2] = c0z;
            out[q + 3] = c1x; out[q + 4] = c1y; out[q + 5] = c1z;
            out[q + 6] = c2x; out[q + 7] = c2y; out[q + 8] = c2z;
            return;
        }
        float inv = 1f / det;
        out[q] = ax * inv; out[q + 1] = ay * inv; out[q + 2] = az * inv;
        out[q + 3] = bx * inv; out[q + 4] = by * inv; out[q + 5] = bz * inv;
        out[q + 6] = cx * inv; out[q + 7] = cy * inv; out[q + 8] = cz * inv;
    }
}
