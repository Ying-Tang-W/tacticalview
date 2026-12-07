package tacticalview.fabric.render;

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

    /** 半透明版本：标准 alpha 混合 + <b>写深度</b>。写深度是"不闪"的来源——每个像素只保留最前面那一层。 */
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
                    .withDepthStencilState(Optional.of(DepthStencilState.DEFAULT))
                    .withCull(false)
                    .build());

    /**
     * 对照用的半透明管线：只做深度测试、<b>不写深度</b>。
     *
     * <p>不写深度时，飘带后面/之后画的东西都能透出来（云就是"之后"画的），代价是同一个像素会被
     * 多层半透明叠加，层数随姿态变化 → 亮暗跳变。由 {@code /tv blenddepth off} 切换，用来对比。
     */
    private static final RenderPipeline PIPELINE_BLEND_NODEPTH = RenderPipelines.register(
            RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
                    .withLocation(Identifier.fromNamespaceAndPath(TacticalViewClient.MOD_ID, "pipeline/pbr_static_blend_nodepth"))
                    .withVertexShader(SHADER)
                    .withFragmentShader(SHADER)
                    .withVertexBinding(0, FORMAT)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .withBindGroupLayout(BindGroupLayouts.FOG)
                    .withBindGroupLayout(BindGroupLayouts.LIGHTING)
                    .withBindGroupLayout(TEXTURES)
                    .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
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
        boolean blend;
        /**
         * 半透明部件的固定绘制层序（数字小的先画）：身体 → 衣服 → 飘带。
         *
         * <p>为什么不用"按离相机距离排序"：距离是逐帧变的，部件之间的先后会在两帧之间整体互换，
         * 而 alpha 叠加对顺序敏感——一互换，重叠处的颜色就跳一下。更要紧的是排序是按<b>部件包围盒中心</b>
         * 算的：飘带这种长长的拖尾，中心远在身后，于是它被当成"远"的、先画，可它拖在身前的那些三角形
         * 先写了深度，后面画的腿就被深度测试整片剔掉了——"透过飘带看不见腿"。
         *
         * <p>固定层序 + 深度测试 + 写深度三者配合：谁在前面由深度测试决定（正确），
         * 谁先参与混合由层序决定（稳定）。顺序一帧都不变，所以不会因为排序抖动而闪。
         */
        int order;
        float dist2;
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
    }

    /** 蒙皮结果的"一帧快照"：提取阶段生成（不可变），绘制准备阶段消费。 */
    private record PaletteSnapshot(long id, float[] palette, float[] normalPalette) {}

    /** 已被新帧替换、等 GPU 用完后再释放的旧缓冲。 */
    private record Retired(long frame, GpuBuffer buffer) {}

    // 资源（渲染线程里延迟创建）
    private GltfModel gltf;
    private Spec spec;
    private final List<Part> parts = new java.util.ArrayList<>();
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
                java.util.Map<Integer, NativeImage> decoded = new java.util.HashMap<>();
                for (Part part : built) {
                    if (part.material >= 0 && part.material < g.materials.size()) {
                        GltfModel.Material mat = g.materials.get(part.material);
                        part.emissiveStrength = mat.emissiveStrength;
                        // 不看 alphaMode（很多导出的模型没标 BLEND，但贴图里带着渐变透明度）：
                        // 直接看这个部件的 UV 实际采到的贴图区域有没有半透明
                        if (mat.baseColorImage >= 0) {
                            NativeImage img = decoded.computeIfAbsent(mat.baseColorImage, i -> decode(g, i));
                            part.blend = usesTranslucentTexels(part.uvs, img);
                        }
                        part.order = drawOrder(mat.name, part.material);
                    }
                    tris += part.indices.length / 3;
                }
                // 解码出来的图只用来读 alpha，判完就释放
                for (NativeImage img : decoded.values()) {
                    if (img != null) {
                        img.close();
                    }
                }
                // 不透明部分在前，半透明在后
                built.sort(java.util.Comparator.comparing((Part pt) -> pt.blend));
                this.gltf = g;
                this.spec = sp;
                this.parts.addAll(built);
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
                TacticalViewClient.LOGGER.info("PBR translucent parts: {}", parts.stream().filter(pt -> pt.blend).count());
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

    /**
     * 半透明部件的固定绘制层序：0 = 身体/腿/皮肤，1 = 衣服/裙摆，2 = 飘带（最后画）。
     *
     * <p>身体先画，飘带最后画——这样"飘带在前面、腿在后面"时，腿已经在帧缓冲里，
     * 飘带混合上去就能看见腿；反过来（飘带在腿后面）深度测试会把它挡掉，不会穿模。
     */
    private static int drawOrder(String materialName, int materialIndex) {
        String n = materialName == null ? "" : materialName.toLowerCase(java.util.Locale.ROOT);
        if (n.contains("streamer") || n.contains("piaodai") || n.contains("ribbon")) {
            return 2;
        }
        if (n.contains("leg") || n.contains("skin") || n.contains("face") || n.contains("body")) {
            return 0;
        }
        return 1;
    }

    /**
     * 解码贴图，只为了在 CPU 侧读 alpha。必须用 {@link NativeImage}：
     * {@code ImageIO} 在游戏里会失败（Knot 类加载器下拿不到 AWT 的编解码插件 / 临时文件不可写），
     * 失败后 {@code img == null}，于是"这个部件透不透"全部判成不透——整份模型变成完全不透明，
     * 表现就是"飘带像塑料、透不过去"，而且日志里只有一行 {@code PBR translucent parts: 0}。
     */
    private static NativeImage decode(GltfModel g, int imageIndex) {
        try {
            byte[] data = g.images.get(imageIndex).data;
            return data == null ? null : NativeImage.read(data);
        } catch (Exception e) {
            return null;
        }
    }

    /** 按顶点 UV 采样贴图 alpha：超过 3% 的采样点 alpha < 245 就认为这个部件是半透明的。 */
    private static boolean usesTranslucentTexels(float[] uvs, NativeImage img) {
        if (img == null) {
            return false;
        }
        int n = uvs.length / 2, hits = 0, step = Math.max(1, n / 4000);
        int samples = 0;
        for (int i = 0; i < n; i += step) {
            float u = uvs[i * 2] - (float) Math.floor(uvs[i * 2]);
            float v = uvs[i * 2 + 1] - (float) Math.floor(uvs[i * 2 + 1]);
            int x = Math.min(img.getWidth() - 1, (int) (u * img.getWidth()));
            int y = Math.min(img.getHeight() - 1, (int) (v * img.getHeight()));
            if ((img.getPixel(x, y) >>> 24) < 245) hits++;
            samples++;
        }
        return samples > 0 && hits * 100L > samples * 3L;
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
                    ByteBuffer vb = ByteBuffer.allocateDirect(inter.length * 4).order(ByteOrder.nativeOrder());
                    vb.asFloatBuffer().put(inter);
                    part.vertexBuffer = device.createBuffer(() -> "TacticalView PBR vertices",
                            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, vb);
                } else {
                    // 蒙皮部件的顶点缓冲每帧重建（见 uploadSkinned），这里只准备复用的上传缓冲
                    part.upload = ByteBuffer.allocateDirect(part.skinned.vertexData.length * 4).order(ByteOrder.nativeOrder());
                }
                ByteBuffer ib = ByteBuffer.allocateDirect(part.indices.length * 4).order(ByteOrder.nativeOrder());
                ib.asIntBuffer().put(part.indices);
                part.indexBuffer = device.createBuffer(() -> "TacticalView PBR indices",
                        GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, ib);

                int mi = part.material;
                GltfModel.Material mat = (mi >= 0 && mi < gltf.materials.size()) ? gltf.materials.get(mi) : new GltfModel.Material();
                boolean hasMr = mat.metallicRoughnessImage >= 0;
                // 没有金属度/粗糙度贴图时，glTF 默认的 metallic=1 会让整件东西变成黑色金属，改用非金属的保守值
                part.factors.set(hasMr ? mat.metallic : 0f, hasMr ? mat.roughness : 0.7f, part.blend ? 1f : 0f);
                part.baseColor = texture(device, encoder, mat.baseColorImage, 255, 255, 255);
                part.metalRough = texture(device, encoder, mat.metallicRoughnessImage, 255, 255, 255);
                part.normal = texture(device, encoder, mat.normalImage, 128, 128, 255);
                part.emissive = texture(device, encoder, mat.emissiveImage, 0, 0, 0);
            }
            uploaded = true;
            TacticalViewClient.LOGGER.info("PBR model uploaded to the GPU: {} parts, {} textures", parts.size(), ownedTextures.size());
        } catch (Throwable t) {
            failed = true;
            TacticalViewClient.LOGGER.error("Failed to upload PBR model; it will not be drawn", t);
        }
    }

    /** 1x1 纯色贴图，直接造 NativeImage（不经 ImageIO，见 {@link #texture} 里的说明）。 */
    private static NativeImage solidImage(int r, int g, int b) {
        NativeImage img = new NativeImage(1, 1, false);
        img.setPixel(0, 0, 0xFF000000 | (r << 16) | (g << 8) | b);
        return img;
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
        // 贴图一律用 NativeImage 走：真实贴图直接读 PNG 字节，缺图时现造 1x1。
        // 不能用 ImageIO——它要靠临时文件做缓存，受限环境下会抛 "Can't create cache file!"，
        // 一抛就整份模型上传失败（模型直接不显示），而且日志只有一行不容易看出来。
        NativeImage image = real ? NativeImage.read(gltf.images.get(imageIndex).data) : solidImage(r, g, b);
        try (NativeImage img = image) {
            GpuTexture tex = device.createTexture(() -> "TacticalView image " + imageIndex,
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, img.getWidth(), img.getHeight(), 1, 1);
            encoder.writeToTexture(tex, img);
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
        // 半透明部件的绘制次序：不透明在前；半透明内部按固定层序（身体 → 衣服 → 飘带），
        // 同层按材质下标。完全不看距离——距离逐帧变，部件先后会在两帧之间整体互换，
        // 重叠处的混合结果就跟着跳（"变亮/变暗/透明度消失"）。谁在前面交给深度测试。
        parts.sort(java.util.Comparator.comparing((Part pt) -> pt.blend)
                .thenComparing((Part pt) -> pt.blend ? pt.order : 0)
                .thenComparing((Part pt) -> pt.material));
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
        // 0 = 不透明，1 = 半透明（写深度，默认），2 = 半透明（不写深度，对照用）
        RenderPipeline blendPipe = settings.blendDepthWrite ? PIPELINE_BLEND : PIPELINE_BLEND_NODEPTH;
        int currentState = 0;
        pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
        RenderSystem.bindDefaultUniforms(pass);
        for (Part part : parts) {
            int state = part.blend ? (settings.blendDepthWrite ? 1 : 2) : 0;
            if (state != currentState) {
                currentState = state;
                pass.setPipeline(RenderSystem.getCompiledPipeline(state == 0 ? PIPELINE : blendPipe));
                RenderSystem.bindDefaultUniforms(pass);
            }
            if (part.vertexBuffer == null) {
                continue; // 蒙皮部件的第一帧结果还没上传
            }
            // xy = 方块光/天空光，z = 自发光倍率（材质 emissive_strength * 全局调试倍率）
            colorModulator.set(block, sky, part.emissiveStrength * settings.emissiveMul, 1f);
            GpuBufferSlice dyn = RenderSystem.getDynamicUniforms().writeTransform(mv, colorModulator, part.factors, textureMatrix);
            pass.setUniform("DynamicTransforms", dyn);
            pass.setUniform("TvBaseColor", part.baseColor, linear);
            pass.setUniform("TvMetalRough", part.metalRough, linear);
            pass.setUniform("TvNormal", part.normal, linear);
            pass.setUniform("TvEmissive", part.emissive, linear);
            pass.setUniform("TvLightmap", lightmap, clamp);
            pass.setVertexBuffer(0, part.vertexBuffer.slice());
            pass.setIndexBuffer(part.indexBuffer, IndexType.INT);
            pass.drawIndexed(part.indices.length, 1, 0, 0, 0);
        }
        pass.popDebugGroup();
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
