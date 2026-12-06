package tacticalview.fabric.render;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import javax.imageio.ImageIO;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import tacticalview.core.anim.AnimationPlayer;
import tacticalview.core.anim.Animator;
import tacticalview.core.debug.DebugSettings;
import tacticalview.core.gltf.GltfLoader;
import tacticalview.core.gltf.GltfModel;
import tacticalview.core.mesh.StaticMesh;
import tacticalview.core.math.Mat4;
import tacticalview.core.mesh.SkinnedMesh;
import tacticalview.core.mesh.SkinnedMeshBaker;
import tacticalview.core.mesh.SkinnedModel;
import tacticalview.core.mesh.StaticMeshBaker;
import tacticalview.fabric.TacticalViewClient;

/**
 * PBR 模型渲染（静态道具 + 蒙皮动画角色）：自带着色器（pbr.vsh/fsh）、自己的顶点格式和 PNG 贴图上传。
 * 模型来自 /assets/tacticalview/models/kurong_pbr.glb（第三方素材，不进仓库，放进本地 resources 即可）。
 * 材质贴图：baseColor / metallicRoughness / normal / emissive；原版光照贴图做环境光。
 */
public final class PbrModelRenderer {
    /**
     * 模型候选，按顺序取第一个存在的：路径、只取名字含这些子串的节点、缩放、离地高度、是否自转、
     * 是否带骨骼动画、朝向修正（度，使模型的"正面"对准 +Z）。
     * wangzhaojun：待机动画里脸朝 +Z 偏 20° 左右（实测），所以默认 -20° 修正。
     */
    private record Spec(String path, List<String> include, float scale, float yOffset, boolean spin,
                        boolean animated, float yawDeg) {}

    private static final List<Spec> SPECS = List.of(
            new Spec("/assets/tacticalview/models/wangzhaojun.glb", null, 1.35f, 0f, false, true, -20f),
            new Spec("/assets/tacticalview/models/kurong_pbr.glb", List.of("obj_model_01"), 1f, 1.8f, true, false, 0f));

    /** pos(3f) normal(3f) uv(2f) tangent(4f) = 48 字节 */
    private static final VertexFormat FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("Normal", GpuFormat.RGB32_FLOAT)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("Tangent", GpuFormat.RGBA32_FLOAT)
            .build();

    private static final BindGroupLayout TEXTURES = BindGroupLayout.builder()
            .withUniform("TvBaseColor", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("TvMetalRough", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("TvNormal", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("TvEmissive", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("TvLightmap", UniformType.COMBINED_IMAGE_SAMPLER)
            .build();

    private static final Identifier SHADER = Identifier.fromNamespaceAndPath(TacticalViewClient.MOD_ID, "core/pbr");

    private static final RenderPipeline PIPELINE = RenderPipelines.register(
            RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
                    .withLocation(Identifier.fromNamespaceAndPath(TacticalViewClient.MOD_ID, "pipeline/pbr_static"))
                    .withVertexShader(SHADER)
                    .withFragmentShader(SHADER)
                    .withVertexBinding(0, FORMAT)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .withBindGroupLayout(BindGroupLayouts.FOG)
                    .withBindGroupLayout(BindGroupLayouts.LIGHTING)
                    .withBindGroupLayout(TEXTURES)
                    .withDepthStencilState(Optional.of(DepthStencilState.DEFAULT))
                    .withCull(false)
                    .build());

    /**
     * 半透明通道：标准 alpha 混合，做深度测试但不写深度（所以半透明之间不会互相挡，云也能透出来）。
     * 比较方式沿用 DEFAULT（反向 Z），只关掉写入。
     */
    private static final RenderPipeline PIPELINE_BLEND = RenderPipelines.register(
            RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
                    .withLocation(Identifier.fromNamespaceAndPath(TacticalViewClient.MOD_ID, "pipeline/pbr_static_blend"))
                    .withVertexShader(SHADER)
                    .withFragmentShader(SHADER)
                    .withVertexBinding(0, FORMAT)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .withBindGroupLayout(BindGroupLayouts.FOG)
                    .withBindGroupLayout(BindGroupLayouts.LIGHTING)
                    .withBindGroupLayout(TEXTURES)
                    .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                    // 比较方式沿用 DEFAULT（反向 Z），只关掉写入
                    .withDepthStencilState(Optional.of(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false)))
                    .withCull(false)
                    .build());

    private static final PbrModelRenderer INSTANCE = new PbrModelRenderer();

    public static PbrModelRenderer getInstance() {
        return INSTANCE;
    }

    /** 一个材质对应一个部件。 */
    private static final class Part {
        /** 静态部件用 mesh，蒙皮部件用 skinned，二选一。 */
        final StaticMesh mesh;
        final SkinnedMesh skinned;
        final int material;
        final int[] indices;
        final float[] uvs;
        /** 包围盒：静态部件固定，蒙皮部件每帧随蒙皮更新。 */
        final float[] bounds;
        final Vector3f factors = new Vector3f();
        float emissiveStrength = 1f;
        /**
         * 贴图里有 alpha < 245 的像素。这样的部件在不透明通道只画 alpha >= 0.96 的像素（写深度），
         * 其余像素交给半透明通道；两个通道的阈值互补，不会重复也不会漏。
         */
        boolean gradient;
        /** 覆盖了半透明纹素、需要进半透明通道的三角形序号。 */
        int[] candTris = new int[0];
        float[] staticData;
        GpuBuffer vertexBuffer, indexBuffer;
        GpuTextureView baseColor, metalRough, normal, emissive;
        /** 蒙皮部件每帧复用的上传缓冲（直接内存）。 */
        ByteBuffer upload;

        Part(StaticMesh mesh) {
            this.mesh = mesh;
            this.skinned = null;
            this.material = mesh.material;
            this.indices = mesh.indices;
            this.uvs = mesh.uvs;
            this.bounds = mesh.bounds;
        }

        Part(SkinnedMesh skinned) {
            this.mesh = null;
            this.skinned = skinned;
            this.material = skinned.material;
            this.indices = skinned.indices;
            this.uvs = skinned.uvs;
            this.bounds = skinned.bounds;
        }

        float[] vertexData() {
            return skinned != null ? skinned.vertexData : staticData;
        }
    }

    /** 蒙皮结果的"一帧快照"：提取阶段生成（不可变），绘制准备阶段消费。 */
    private record PaletteSnapshot(long id, float[] palette, float[] normalPalette) {}

    /** 已被新帧替换、等 GPU 用完后再释放的旧缓冲。 */
    private record Retired(long frame, GpuBuffer buffer) {}

    // 资源（渲染线程里延迟创建）
    private GltfModel gltf;
    private Spec spec;
    private final List<Part> parts = new java.util.ArrayList<>();

    // 半透明批次：所有"半透明候选三角形"按深度分层、层内按部件归组，每帧重建一份顶点缓冲
    private int[] candPart = new int[0], candTri = new int[0], sortedIdx = new int[0], bucketOf = new int[0];
    private float[] candDist = new float[0];
    private int[] bucketStart = new int[0], bucketCursor = new int[0];
    private int[] runPart = new int[0], runStart = new int[0], runCount = new int[0];
    private int runN;
    private long[] sortKeys = new long[0];
    /** 半透明分层用的固定包围球（模型空间）：边界不随当帧三角形分布变化，三角形才不会在层间来回跳。 */
    private float blendCx, blendCy, blendCz, blendRadius = 1f;
    private float[] blendVerts = new float[0];
    private ByteBuffer blendUpload;
    private GpuBuffer blendVertexBuffer, blendIndexBuffer;
    private final Vector3f tmpVec = new Vector3f();
    private final java.util.Map<Integer, GpuTextureView> viewByImage = new java.util.HashMap<>();
    private final java.util.Map<String, GpuTextureView> solidViews = new java.util.HashMap<>();
    private final java.util.List<GpuTexture> ownedTextures = new java.util.ArrayList<>();
    private boolean uploaded;
    private boolean failed;

    // 蒙皮动画（只有 Spec.animated 的模型才有）
    private SkinnedModel skinnedModel;
    private Animator animator;
    private AnimationPlayer player;
    private DebugSettings settings = new DebugSettings();
    private volatile PaletteSnapshot snapshot;
    private long snapshotCounter;
    private long lastPlayerVersion = -1;
    private boolean lastRestPose;
    private long lastUploadedSnapshot = -1;
    private long frame;
    private final java.util.ArrayDeque<Retired> retired = new java.util.ArrayDeque<>();

    // 每帧状态
    private volatile boolean visible;
    private double anchorX, anchorY, anchorZ;
    private float yaw;
    private final Matrix4f modelMatrix = new Matrix4f();
    private final Vector4f colorModulator = new Vector4f();
    private final Vector3f materialFactors = new Vector3f();
    private final Matrix4f textureMatrix = new Matrix4f();

    private PbrModelRenderer() {}

    /** 在客户端初始化时调用：只在 CPU 端读取并烘焙，GPU 资源等第一次绘制前再建。 */
    public void load() {
        for (Spec sp : SPECS) {
            try (InputStream in = PbrModelRenderer.class.getResourceAsStream(sp.path())) {
                if (in == null) {
                    continue;
                }
                GltfModel g = GltfLoader.loadGlb(in.readAllBytes());
                List<Part> built = new java.util.ArrayList<>();
                SkinnedModel sm = null;
                if (sp.animated()) {
                    sm = SkinnedMeshBaker.bake(g);
                    for (SkinnedMesh m : sm.meshes) {
                        built.add(new Part(m));
                    }
                } else {
                    for (StaticMesh m : StaticMeshBaker.bakeByMaterial(g, sp.include())) {
                        built.add(new Part(m));
                    }
                }
                int tris = 0;
                java.util.Map<Integer, BufferedImage> decoded = new java.util.HashMap<>();
                for (Part part : built) {
                    if (part.material >= 0 && part.material < g.materials.size()) {
                        GltfModel.Material mat = g.materials.get(part.material);
                        part.emissiveStrength = mat.emissiveStrength;
                        // 不看 alphaMode（它按整个材质标，皮肤和丝带常常混在同一材质里，腿还标成 OPAQUE）：
                        // 直接看每个三角形在贴图上实际覆盖的纹素有没有半透明
                        if (mat.baseColorImage >= 0) {
                            BufferedImage img = decoded.computeIfAbsent(mat.baseColorImage, i -> decode(g, i));
                            classify(part, img);
                        }
                    }
                    tris += part.indices.length / 3;
                }
                this.gltf = g;
                this.spec = sp;
                this.parts.addAll(built);
                buildCandidates();
                this.skinnedModel = sm;
                this.settings.setDefaults(sp.scale(), sp.yawDeg());
                if (sm != null) {
                    this.animator = new Animator(g);
                    this.player = new AnimationPlayer(g);
                    this.player.setListener(this::onClipStarted);
                    TacticalViewClient.LOGGER.info("PBR skinned model: {} animations (default order, repeating), palette {}, rest minY {}, pivot {} ({}, {})",
                            g.animations.size(), sm.paletteSize(), sm.restMinY, sm.pivotName, sm.pivotX, sm.pivotZ);
                    for (int i = 0; i < g.animations.size(); i++) {
                        TacticalViewClient.LOGGER.info("  animation {}: {} ({}s)", i + 1, player.shortName(i), player.clipDuration(i));
                    }
                }
                TacticalViewClient.LOGGER.info("PBR translucent candidate triangles: {} of {} ({} parts have any)", candPart.length, tris,
                        parts.stream().filter(pt -> pt.gradient).count());
                TacticalViewClient.LOGGER.info("PBR model {} baked: {} parts, {} triangles", sp.path(), parts.size(), tris);
                return;
            } catch (Exception e) {
                TacticalViewClient.LOGGER.error("Failed to load PBR model " + sp.path(), e);
                parts.clear();
                skinnedModel = null;
                animator = null;
                player = null;
            }
        }
        TacticalViewClient.LOGGER.info("No PBR model found (put wangzhaojun.glb or kurong_pbr.glb into src/client/resources/assets/tacticalview/models/)");
    }

    private void onClipStarted(int index, GltfModel.Animation clip) {
        String text = "[" + (index + 1) + "/" + player.clipCount() + "] " + player.shortName(index)
                + " (" + String.format(java.util.Locale.ROOT, "%.2f", clip.duration) + "s)";
        TacticalViewClient.LOGGER.info("Animation started {}", text);
        if (settings.announce) {
            TvChat.print("▶ " + text);
        }
    }

    private static BufferedImage decode(GltfModel g, int imageIndex) {
        try {
            return ImageIO.read(new java.io.ByteArrayInputStream(g.images.get(imageIndex).data));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 找出需要走半透明通道的三角形：把三角形在贴图（UV 空间）里覆盖的纹素逐个查一遍，只要有 alpha < 245 的就算。
     * 比只看顶点处采样准确得多（大三角形中间穿过渐变带时不会漏）。
     */
    private static void classify(Part part, BufferedImage img) {
        if (img == null || !img.getColorModel().hasAlpha()) {
            return;
        }
        int[] idx = part.indices;
        int[] tmp = new int[idx.length / 3];
        int n = 0;
        for (int t = 0; t < tmp.length; t++) {
            if (coversTranslucent(img, part.uvs, idx[t * 3], idx[t * 3 + 1], idx[t * 3 + 2])) {
                tmp[n++] = t;
            }
        }
        part.candTris = java.util.Arrays.copyOf(tmp, n);
        part.gradient = n > 0;
    }

    private static boolean coversTranslucent(BufferedImage img, float[] uv, int a, int b, int c) {
        int w = img.getWidth(), h = img.getHeight();
        float ax = uv[a * 2] * w, ay = uv[a * 2 + 1] * h, bx = uv[b * 2] * w, by = uv[b * 2 + 1] * h,
                cx = uv[c * 2] * w, cy = uv[c * 2 + 1] * h;
        // UV 可能超出 [0,1)（repeat）：先平移到重心所在的那个周期里
        float ox = (float) Math.floor((ax + bx + cx) / 3f / w) * w, oy = (float) Math.floor((ay + by + cy) / 3f / h) * h;
        ax -= ox; bx -= ox; cx -= ox;
        ay -= oy; by -= oy; cy -= oy;
        int x0 = (int) Math.floor(Math.min(ax, Math.min(bx, cx))), x1 = (int) Math.ceil(Math.max(ax, Math.max(bx, cx)));
        int y0 = (int) Math.floor(Math.min(ay, Math.min(by, cy))), y1 = (int) Math.ceil(Math.max(ay, Math.max(by, cy)));
        int stepX = Math.max(1, (x1 - x0) / 64), stepY = Math.max(1, (y1 - y0) / 64);
        float den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy);
        for (int y = y0; y <= y1; y += stepY) {
            for (int x = x0; x <= x1; x += stepX) {
                float px = x + 0.5f, py = y + 0.5f;
                boolean inside;
                if (Math.abs(den) < 1e-9f) {
                    inside = true;
                } else {
                    float l1 = ((by - cy) * (px - cx) + (cx - bx) * (py - cy)) / den;
                    float l2 = ((cy - ay) * (px - cx) + (ax - cx) * (py - cy)) / den;
                    float l3 = 1f - l1 - l2;
                    inside = l1 >= -0.02f && l2 >= -0.02f && l3 >= -0.02f;
                }
                if (!inside && !(x == x0 && y == y0)) {
                    continue;
                }
                if ((img.getRGB(Math.floorMod(x, w), Math.floorMod(y, h)) >>> 24) < 245) {
                    return true;
                }
            }
        }
        return false;
    }

    private void buildCandidates() {
        int n = 0;
        for (Part p : parts) n += p.candTris.length;
        candPart = new int[n];
        candTri = new int[n];
        int k = 0;
        for (int pi = 0; pi < parts.size(); pi++) {
            for (int t : parts.get(pi).candTris) {
                candPart[k] = pi;
                candTri[k] = t;
                k++;
            }
        }
        candDist = new float[n];
        sortKeys = new long[n];
        sortedIdx = new int[n];
        bucketOf = new int[n];
        blendVerts = new float[n * 3 * 12];
        float[] u = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (Part p : parts) {
            for (int a = 0; a < 3; a++) {
                u[a] = Math.min(u[a], p.bounds[a]);
                u[a + 3] = Math.max(u[a + 3], p.bounds[a + 3]);
            }
        }
        if (!parts.isEmpty()) {
            blendCx = (u[0] + u[3]) * 0.5f;
            blendCy = (u[1] + u[4]) * 0.5f;
            blendCz = (u[2] + u[5]) * 0.5f;
            float dx = u[3] - u[0], dy = u[4] - u[1], dz = u[5] - u[2];
            // 静息姿态的包围球再放大一些：动画里飘带会甩出静息包围盒
            blendRadius = Math.max(0.1f, 0.5f * (float) Math.sqrt(dx * dx + dy * dy + dz * dz) * 1.4f);
        }
    }

    public boolean hasModel() {
        return !parts.isEmpty() && !failed;
    }

    /** 提取阶段调用：设置模型在世界中的位置与朝向（世界坐标，脚下原点）。 */
    public void place(double x, double y, double z, float yawRadians) {
        this.anchorX = x;
        this.anchorY = y;
        this.anchorZ = z;
        this.yaw = yawRadians;
        this.visible = hasModel();
    }

    public void hide() {
        this.visible = false;
    }

    // ------------------------------------------------------------------ GPU 资源

    private static GpuBuffer indexBuffer(GpuDevice device, int[] indices) {
        if (indices.length == 0) {
            return null;
        }
        ByteBuffer ib = ByteBuffer.allocateDirect(indices.length * 4).order(ByteOrder.nativeOrder());
        ib.asIntBuffer().put(indices);
        return device.createBuffer(() -> "TacticalView PBR indices", GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, ib);
    }

    private void ensureUploaded() {
        if (uploaded || failed) {
            return;
        }
        try {
            GpuDevice device = RenderSystem.getDevice();
            CommandEncoder encoder = device.createCommandEncoder();
            for (Part part : parts) {
                if (part.mesh != null) {
                    float[] inter = part.mesh.interleave();
                    part.staticData = inter;
                    ByteBuffer vb = ByteBuffer.allocateDirect(inter.length * 4).order(ByteOrder.nativeOrder());
                    vb.asFloatBuffer().put(inter);
                    part.vertexBuffer = device.createBuffer(() -> "TacticalView PBR vertices",
                            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, vb);
                } else {
                    // 蒙皮部件的顶点缓冲每帧重建（见 uploadSkinned），这里只准备复用的上传缓冲
                    part.upload = ByteBuffer.allocateDirect(part.skinned.vertexData.length * 4).order(ByteOrder.nativeOrder());
                }
                part.indexBuffer = indexBuffer(device, part.indices);

                int mi = part.material;
                GltfModel.Material mat = (mi >= 0 && mi < gltf.materials.size()) ? gltf.materials.get(mi) : new GltfModel.Material();
                boolean hasMr = mat.metallicRoughnessImage >= 0;
                // 没有金属度/粗糙度贴图时，glTF 默认的 metallic=1 会让整件东西变成黑色金属，改用非金属的保守值
                part.factors.set(hasMr ? mat.metallic : 0f, hasMr ? mat.roughness : 0.7f, 0f); // z（是否混合）在 draw() 里按每次绘制设置
                part.baseColor = texture(device, encoder, mat.baseColorImage, 255, 255, 255);
                part.metalRough = texture(device, encoder, mat.metallicRoughnessImage, 255, 255, 255);
                part.normal = texture(device, encoder, mat.normalImage, 128, 128, 255);
                part.emissive = texture(device, encoder, mat.emissiveImage, 0, 0, 0);
            }
            if (candPart.length > 0) {
                // 半透明批次的顶点是按绘制顺序排好的三角形汤，索引就是 0,1,2,...
                blendUpload = ByteBuffer.allocateDirect(blendVerts.length * 4).order(ByteOrder.nativeOrder());
                int[] identity = new int[candPart.length * 3];
                for (int i = 0; i < identity.length; i++) identity[i] = i;
                blendIndexBuffer = indexBuffer(device, identity);
            }
            uploaded = true;
            TacticalViewClient.LOGGER.info("PBR model uploaded to the GPU: {} parts, {} textures", parts.size(), ownedTextures.size());
        } catch (Throwable t) {
            failed = true;
            TacticalViewClient.LOGGER.error("Failed to upload PBR model; it will not be drawn", t);
        }
    }

    /** 同一张图片只上传一次；没有图片时用 1x1 纯色贴图（同色共用）。 */
    private GpuTextureView texture(GpuDevice device, CommandEncoder encoder, int imageIndex, int r, int g, int b)
            throws Exception {
        boolean real = imageIndex >= 0 && imageIndex < gltf.images.size() && gltf.images.get(imageIndex).data != null;
        if (real) {
            GpuTextureView cached = viewByImage.get(imageIndex);
            if (cached != null) {
                return cached;
            }
        } else {
            GpuTextureView cached = solidViews.get(r + "," + g + "," + b);
            if (cached != null) {
                return cached;
            }
        }
        byte[] png;
        if (real) {
            png = gltf.images.get(imageIndex).data;
        } else {
            BufferedImage solid = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
            solid.setRGB(0, 0, 0xFF000000 | (r << 16) | (g << 8) | b);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(solid, "png", bos);
            png = bos.toByteArray();
        }
        try (NativeImage image = NativeImage.read(png)) {
            GpuTexture tex = device.createTexture(() -> "TacticalView image " + imageIndex,
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, image.getWidth(), image.getHeight(), 1, 1);
            encoder.writeToTexture(tex, image);
            ownedTextures.add(tex);
            GpuTextureView view = device.createTextureView(tex);
            if (real) {
                viewByImage.put(imageIndex, view);
            } else {
                solidViews.put(r + "," + g + "," + b, view);
            }
            return view;
        }
    }

    // ------------------------------------------------------------------ 绘制

    /** 在 prepare 阶段调用：上传最新的蒙皮结果，算出相机相对的模型矩阵。 */
    public void prepare(double camX, double camY, double camZ) {
        frame++;
        // GPU 上传必须在任何渲染通道之外进行，所以放在这里而不是 draw()
        if (visible) {
            ensureUploaded();
            uploadSkinned();
        }
        while (!retired.isEmpty() && retired.peek().frame() <= frame - 3) {
            retired.poll().buffer().close();
        }
        float scale = settings.scale;
        float yawTotal = yaw + (float) Math.toRadians(settings.yawOffsetDeg);
        modelMatrix.identity()
                .translate((float) (anchorX - camX) + settings.offsetX,
                        (float) (anchorY - camY) + settings.offsetY,
                        (float) (anchorZ - camZ) + settings.offsetZ)
                .rotateY(yawTotal)
                .scale(scale);
        if (skinnedModel != null) {
            // 模型空间里把骨盆挪到原点、脚底放到 y=0，缩放/转向都绕脚下中心
            modelMatrix.translate(-skinnedModel.pivotX, -skinnedModel.restMinY, -skinnedModel.pivotZ);
        }
        buildBlendBatch();
    }

    /**
     * 半透明批次：对所有"半透明候选三角形"按到相机的距离分成若干深度层（远的在前），层内再按部件归组。
     * 为什么不逐三角形精确排序：这个模型的 1.7 万个半透明三角形里，裙子、丝带、身体的三角形在深度上
     * 高度交错，精确排序后要切成上千段绘制；分层之后绘制段数不超过 层数 x 部件数。
     * 层内顺序有误差（约 模型深度范围/层数），肉眼上看不出；转动视角时层间顺序是连续变化的，不会整块跳变。
     */
    private void buildBlendBatch() {
        runN = 0;
        int n = candPart.length;
        if (!uploaded || failed || n == 0 || !visible || !settings.blendPass) {
            return;
        }
        if (skinnedModel != null && snapshot == null) {
            return; // 还没有任何蒙皮结果
        }
        int layers = Math.max(1, Math.min(settings.blendLayers, 512));
        int pc = parts.size();
        float dmax;
        for (int i = 0; i < n; i++) {
            Part part = parts.get(candPart[i]);
            float[] d = part.vertexData();
            int[] idx = part.indices;
            int t = candTri[i] * 3;
            int a = idx[t] * 12, b = idx[t + 1] * 12, c = idx[t + 2] * 12;
            modelMatrix.transformPosition((d[a] + d[b] + d[c]) / 3f, (d[a + 1] + d[b + 1] + d[c + 1]) / 3f,
                    (d[a + 2] + d[b + 2] + d[c + 2]) / 3f, tmpVec);
            float dist = (float) Math.sqrt(tmpVec.lengthSquared());
            candDist[i] = dist;
        }
        // 分层范围固定为"相机到模型中心的距离 ± 包围球半径"（缩放后），不用当帧的最近/最远三角形
        modelMatrix.transformPosition(blendCx, blendCy, blendCz, tmpVec);
        float centerDist = (float) Math.sqrt(tmpVec.lengthSquared());
        float radius = blendRadius * settings.scale;
        dmax = centerDist + radius;
        float range = 2f * radius;
        int buckets = layers * pc;
        if (bucketStart.length < buckets + 1) {
            bucketStart = new int[buckets + 1];
            bucketCursor = new int[buckets + 1];
            runPart = new int[buckets];
            runStart = new int[buckets];
            runCount = new int[buckets];
        }
        java.util.Arrays.fill(bucketStart, 0, buckets + 1, 0);
        for (int i = 0; i < n; i++) {
            int layer = Math.max(0, Math.min(layers - 1, (int) ((dmax - candDist[i]) / range * layers))); // 最远的在第 0 层
            int bucket = layer * pc + candPart[i];
            bucketOf[i] = bucket;
            bucketStart[bucket + 1]++;
        }
        for (int b = 0; b < buckets; b++) {
            bucketStart[b + 1] += bucketStart[b];
        }
        System.arraycopy(bucketStart, 0, bucketCursor, 0, buckets + 1);
        for (int i = 0; i < n; i++) {
            sortedIdx[bucketCursor[bucketOf[i]]++] = i;
        }
        // 每个（层, 部件）桶内再按精确距离从远到近排序：同一部件内的三角形顺序因此与层边界无关，
        // 不会在层与层之间来回翻动（正数 float 的位模式与数值同序，用 MAX_VALUE 减去它得到降序）
        for (int k = 0; k < n; k++) {
            int i = sortedIdx[k];
            sortKeys[k] = ((long) (Integer.MAX_VALUE - Float.floatToIntBits(candDist[i])) << 32) | i;
        }
        for (int b = 0; b < buckets; b++) {
            if (bucketStart[b + 1] - bucketStart[b] > 1) {
                java.util.Arrays.sort(sortKeys, bucketStart[b], bucketStart[b + 1]);
            }
        }
        for (int k = 0; k < n; k++) {
            sortedIdx[k] = (int) (sortKeys[k] & 0xffffffffL);
        }
        for (int b = 0; b < buckets; b++) {
            int start = bucketStart[b], end = bucketStart[b + 1];
            if (end > start) {
                runPart[runN] = b % pc;
                runStart[runN] = start * 3;
                runCount[runN] = (end - start) * 3;
                runN++;
            }
        }
        for (int k = 0; k < n; k++) {
            int i = sortedIdx[k];
            Part part = parts.get(candPart[i]);
            float[] d = part.vertexData();
            int[] idx = part.indices;
            int t = candTri[i] * 3;
            for (int j = 0; j < 3; j++) {
                System.arraycopy(d, idx[t + j] * 12, blendVerts, (k * 3 + j) * 12, 12);
            }
        }
        try {
            blendUpload.clear();
            blendUpload.asFloatBuffer().put(blendVerts);
            GpuBuffer fresh = RenderSystem.getDevice().createBuffer(() -> "TacticalView PBR translucent vertices",
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, blendUpload);
            if (blendVertexBuffer != null) {
                retired.add(new Retired(frame, blendVertexBuffer));
            }
            blendVertexBuffer = fresh;
        } catch (Throwable t) {
            failed = true;
            runN = 0;
            TacticalViewClient.LOGGER.error("Failed to upload translucent vertices; the model will not be drawn", t);
        }
    }

    /**
     * 提取阶段调用（每帧）：推进动画时间线，必要时算出新的关节调色板并发布快照。
     * 暂停/播完时姿态没变就不重复计算。
     */
    public void tick(float dtSeconds) {
        if (player == null || skinnedModel == null || !visible) {
            return;
        }
        player.update(dtSeconds);
        boolean rest = settings.restPose;
        if (player.version() == lastPlayerVersion && rest == lastRestPose && snapshot != null) {
            return;
        }
        lastPlayerVersion = player.version();
        lastRestPose = rest;
        var pose = rest ? animator.restPose() : player.pose();
        Mat4[] world = animator.computeWorld(pose);
        float[] palette = skinnedModel.newPalette();
        float[] normalPalette = skinnedModel.newNormalPalette();
        skinnedModel.computePalette(world, palette, normalPalette);
        snapshot = new PaletteSnapshot(++snapshotCounter, palette, normalPalette);
    }

    /** 用最新快照给所有蒙皮部件重新蒙皮，并整体换一份新的 GPU 顶点缓冲。 */
    private void uploadSkinned() {
        PaletteSnapshot snap = this.snapshot;
        if (!uploaded || failed || skinnedModel == null || snap == null || snap.id() == lastUploadedSnapshot) {
            return;
        }
        try {
            GpuDevice device = RenderSystem.getDevice();
            for (Part part : parts) {
                if (part.skinned == null) continue;
                part.skinned.skin(snap.palette(), snap.normalPalette());
                part.upload.clear();
                part.upload.asFloatBuffer().put(part.skinned.vertexData);
                GpuBuffer fresh = device.createBuffer(() -> "TacticalView PBR skinned vertices",
                        GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, part.upload);
                if (part.vertexBuffer != null) {
                    retired.add(new Retired(frame, part.vertexBuffer));
                }
                part.vertexBuffer = fresh;
            }
            lastUploadedSnapshot = snap.id();
        } catch (Throwable t) {
            failed = true;
            TacticalViewClient.LOGGER.error("Failed to upload skinned vertices; the model will not be drawn", t);
        }
    }

    public void draw(RenderPass pass) {
        if (!visible || !uploaded) {
            return;
        }
        GpuTextureView lightmap = Minecraft.getInstance().gameRenderer.levelLightmap();
        if (lightmap == null) {
            return;
        }
        // 光照贴图坐标：x=方块光 y=天空光（先用白天户外的固定值，后面接世界亮度）
        float block = settings.blockLight / 15f, sky = settings.skyLight / 15f;
        Matrix4f mv = new Matrix4f(RenderSystem.getModelViewMatrixCopy()).mul(modelMatrix);
        GpuSampler linear = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR);
        GpuSampler clamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

        pass.pushDebugGroup(() -> "TacticalView PBR");
        // 第一遍：不透明通道。带半透明纹素的部件只画 alpha >= 0.96 的像素（模式 2），其余部件照旧（模式 0）
        pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
        RenderSystem.bindDefaultUniforms(pass);
        for (Part part : parts) {
            if (part.vertexBuffer == null || part.indexBuffer == null) {
                continue; // 蒙皮部件的第一帧结果还没上传
            }
            bindPart(pass, part, part.gradient ? 2f : 0f, mv, block, sky, linear, clamp, lightmap);
            pass.setVertexBuffer(0, part.vertexBuffer.slice());
            pass.setIndexBuffer(part.indexBuffer, IndexType.INT);
            pass.drawIndexed(part.indices.length, 1, 0, 0, 0);
        }
        // 第二遍：半透明通道（不写深度）。顶点已按"远 → 近"的深度层排好，每一段是同一部件的连续三角形
        if (runN > 0 && blendVertexBuffer != null && blendIndexBuffer != null) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE_BLEND));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setVertexBuffer(0, blendVertexBuffer.slice());
            pass.setIndexBuffer(blendIndexBuffer, IndexType.INT);
            int last = -1;
            for (int r = 0; r < runN; r++) {
                if (runPart[r] != last) {
                    last = runPart[r];
                    bindPart(pass, parts.get(last), 1f, mv, block, sky, linear, clamp, lightmap);
                }
                // 索引是 0,1,2,... 的恒等序列：第三个参数无论被当成 firstIndex 还是 baseVertex，取到的顶点都一样
                pass.drawIndexed(runCount[r], 1, runStart[r], 0, 0);
            }
        }
        pass.popDebugGroup();
    }

    private void bindPart(RenderPass pass, Part part, float mode, Matrix4f mv, float block, float sky,
                          GpuSampler linear, GpuSampler clamp, GpuTextureView lightmap) {
        // xy = 方块光/天空光，z = 自发光倍率（材质 emissive_strength * 全局调试倍率）
        colorModulator.set(block, sky, part.emissiveStrength * settings.emissiveMul, 1f);
        // ModelOffset.z：0 不透明/镂空，1 半透明通道，2 不透明通道（只画 alpha >= 0.96 的像素）
        part.factors.z = mode;
        GpuBufferSlice dyn = RenderSystem.getDynamicUniforms().writeTransform(mv, colorModulator, part.factors, textureMatrix);
        pass.setUniform("DynamicTransforms", dyn);
        pass.setUniform("TvBaseColor", part.baseColor, linear);
        pass.setUniform("TvMetalRough", part.metalRough, linear);
        pass.setUniform("TvNormal", part.normal, linear);
        pass.setUniform("TvEmissive", part.emissive, linear);
        pass.setUniform("TvLightmap", lightmap, clamp);
    }

    /** 角色/道具相对锚点的离地高度与是否自转，由当前模型规格决定。 */
    public float yOffset() {
        return spec != null ? spec.yOffset() : 0f;
    }

    public boolean spins() {
        return spec != null && spec.spin();
    }

    /** 调试参数（缩放/朝向/光照/自发光...），/tv 指令直接改它。 */
    public DebugSettings settings() {
        return settings;
    }

    /** 动画播放器；静态模型为 null。 */
    public AnimationPlayer player() {
        return player;
    }

    public String info() {
        if (!hasModel()) {
            return "模型：未加载";
        }
        int tris = 0;
        for (Part p : parts) tris += p.indices.length / 3;
        return "模型：" + spec.path().substring(spec.path().lastIndexOf('/') + 1) + "，" + parts.size() + " 部件，" + tris
                + " 三角形" + (skinnedModel != null ? "，调色板 " + skinnedModel.paletteSize() + " 关节" : "（静态）");
    }

    public void close() {
        for (Part part : parts) {
            if (part.vertexBuffer != null) part.vertexBuffer.close();
            if (part.indexBuffer != null) part.indexBuffer.close();
            part.vertexBuffer = null;
            part.indexBuffer = null;
        }
        if (blendVertexBuffer != null) blendVertexBuffer.close();
        if (blendIndexBuffer != null) blendIndexBuffer.close();
        blendVertexBuffer = null;
        blendIndexBuffer = null;
        runN = 0;
        for (Retired r : retired) r.buffer().close();
        retired.clear();
        lastUploadedSnapshot = -1;
        for (GpuTexture t : ownedTextures) t.close();
        ownedTextures.clear();
        viewByImage.clear();
        solidViews.clear();
        uploaded = false;
    }
}
