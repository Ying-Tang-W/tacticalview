package tacticalview.core.mesh;

/**
 * 蒙皮网格（同一材质的所有图元合并成一份）。绑定姿态的数据只读；
 * {@link #skin} 每帧用关节调色板把顶点重新算一遍，写进 {@link #vertexData}（可直接上传 GPU）。
 *
 * 关节下标指向 {@link SkinnedModel} 的全局调色板（多个蒙皮 / 刚性节点共用一张表）。
 * 顶点布局与 {@link StaticMesh#interleave()} 完全一致：pos(3) normal(3) uv(2) tangent(4)，
 * 所以渲染器的顶点格式、着色器都不用改。
 *
 * 线程：skin() 会改 vertexData / bounds，只能由一个线程调用（渲染线程）。
 */
public final class SkinnedMesh {
    public final float[] positions;
    public final float[] normals;
    public final float[] uvs;
    public final float[] tangents;
    /** 每顶点 4 个调色板下标。 */
    public final int[] joints;
    /** 每顶点 4 个权重，和为 1。 */
    public final float[] weights;
    public final int[] indices;
    /** 使用的材质下标（对应 GltfModel.materials），无材质为 -1。 */
    public final int material;

    /** 每帧更新的交错顶点数据（uv 已预先写好，skin() 只改 pos/normal/tangent）。 */
    public final float[] vertexData;
    /** 最近一次 skin() 的包围盒 minX,minY,minZ,maxX,maxY,maxZ。 */
    public final float[] bounds = new float[6];

    public SkinnedMesh(float[] positions, float[] normals, float[] uvs, float[] tangents,
                       int[] joints, float[] weights, int[] indices, int material) {
        this.positions = positions;
        this.normals = normals;
        this.uvs = uvs;
        this.tangents = tangents;
        this.joints = joints;
        this.weights = weights;
        this.indices = indices;
        this.material = material;
        int n = positions.length / 3;
        this.vertexData = new float[n * StaticMesh.FLOATS_PER_VERTEX];
        for (int i = 0; i < n; i++) {
            int o = i * StaticMesh.FLOATS_PER_VERTEX;
            vertexData[o + 6] = uvs[i * 2];
            vertexData[o + 7] = uvs[i * 2 + 1];
        }
        skinBindPose();
    }

    public int vertexCount() {
        return positions.length / 3;
    }

    public int triangleCount() {
        return indices.length / 3;
    }

    /** 线性混合蒙皮（LBS）。
     *
     * @param palette       每个调色板项一个 4x4 矩阵（列主序，16 float），= 关节世界矩阵 * 逆绑定矩阵
     * @param normalPalette 每个调色板项一个 3x3 法线矩阵（列主序，9 float），= 上面矩阵的逆转置
     */
    public void skin(float[] palette, float[] normalPalette) {
        final int n = vertexCount();
        final float[] out = vertexData;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int v = 0; v < n; v++) {
            final float px = positions[v * 3], py = positions[v * 3 + 1], pz = positions[v * 3 + 2];
            final float nx = normals[v * 3], ny = normals[v * 3 + 1], nz = normals[v * 3 + 2];
            final float tx = tangents[v * 4], ty = tangents[v * 4 + 1], tz = tangents[v * 4 + 2];
            float ox = 0, oy = 0, oz = 0;
            float onx = 0, ony = 0, onz = 0;
            float otx = 0, oty = 0, otz = 0;
            for (int k = 0; k < 4; k++) {
                final float w = weights[v * 4 + k];
                if (w <= 0f) {
                    continue;
                }
                final int j = joints[v * 4 + k];
                final int m = j * 16;
                ox += w * (palette[m] * px + palette[m + 4] * py + palette[m + 8] * pz + palette[m + 12]);
                oy += w * (palette[m + 1] * px + palette[m + 5] * py + palette[m + 9] * pz + palette[m + 13]);
                oz += w * (palette[m + 2] * px + palette[m + 6] * py + palette[m + 10] * pz + palette[m + 14]);
                // 切线是沿表面的向量，用矩阵本身的 3x3 部分变换
                otx += w * (palette[m] * tx + palette[m + 4] * ty + palette[m + 8] * tz);
                oty += w * (palette[m + 1] * tx + palette[m + 5] * ty + palette[m + 9] * tz);
                otz += w * (palette[m + 2] * tx + palette[m + 6] * ty + palette[m + 10] * tz);
                final int q = j * 9;
                onx += w * (normalPalette[q] * nx + normalPalette[q + 3] * ny + normalPalette[q + 6] * nz);
                ony += w * (normalPalette[q + 1] * nx + normalPalette[q + 4] * ny + normalPalette[q + 7] * nz);
                onz += w * (normalPalette[q + 2] * nx + normalPalette[q + 5] * ny + normalPalette[q + 8] * nz);
            }
            float len = (float) Math.sqrt(onx * onx + ony * ony + onz * onz);
            if (len < 1e-8f) {
                onx = 0;
                ony = 1;
                onz = 0;
            } else {
                onx /= len;
                ony /= len;
                onz /= len;
            }
            len = (float) Math.sqrt(otx * otx + oty * oty + otz * otz);
            if (len < 1e-8f) {
                otx = 1;
                oty = 0;
                otz = 0;
            } else {
                otx /= len;
                oty /= len;
                otz /= len;
            }
            final int o = v * StaticMesh.FLOATS_PER_VERTEX;
            out[o] = ox;
            out[o + 1] = oy;
            out[o + 2] = oz;
            out[o + 3] = onx;
            out[o + 4] = ony;
            out[o + 5] = onz;
            // o+6, o+7 是 uv，构造时已写好
            out[o + 8] = otx;
            out[o + 9] = oty;
            out[o + 10] = otz;
            out[o + 11] = tangents[v * 4 + 3];
            if (ox < minX) minX = ox;
            if (oy < minY) minY = oy;
            if (oz < minZ) minZ = oz;
            if (ox > maxX) maxX = ox;
            if (oy > maxY) maxY = oy;
            if (oz > maxZ) maxZ = oz;
        }
        if (n == 0) {
            minX = minY = minZ = maxX = maxY = maxZ = 0f;
        }
        bounds[0] = minX;
        bounds[1] = minY;
        bounds[2] = minZ;
        bounds[3] = maxX;
        bounds[4] = maxY;
        bounds[5] = maxZ;
    }

    /** 构造时先把绑定姿态原样写进 vertexData，这样没调用过 skin() 也有合理的数据。 */
    private void skinBindPose() {
        final int n = vertexCount();
        for (int v = 0; v < n; v++) {
            int o = v * StaticMesh.FLOATS_PER_VERTEX;
            System.arraycopy(positions, v * 3, vertexData, o, 3);
            System.arraycopy(normals, v * 3, vertexData, o + 3, 3);
            System.arraycopy(tangents, v * 4, vertexData, o + 8, 4);
        }
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int v = 0; v < n; v++) {
            float x = positions[v * 3], y = positions[v * 3 + 1], z = positions[v * 3 + 2];
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }
        if (n > 0) {
            bounds[0] = minX;
            bounds[1] = minY;
            bounds[2] = minZ;
            bounds[3] = maxX;
            bounds[4] = maxY;
            bounds[5] = maxZ;
        }
    }
}
