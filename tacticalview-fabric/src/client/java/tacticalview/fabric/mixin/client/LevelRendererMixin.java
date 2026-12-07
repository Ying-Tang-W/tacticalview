package tacticalview.fabric.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;

import tacticalview.fabric.render.TacticalRenderer;

/**
 * 26.3 的 Fabric API 不直接提供主场景的 RenderPass，所以在半透明地形绘制处插入我们的绘制。
 * 做法来自 Fabric 官方文档 "Rendering in the World"。
 *
 * <p>位置在 {@code renderGroup}（水、玻璃、冰这些半透明地形）<b>之前</b>。
 * 原版 {@code executeClassicTransparency} 内部的顺序是：
 * 实体半透明 → 半透明地形 → 云 → 天气 → 世界边界。
 *
 * <p>必须放在半透明地形之前：玻璃和水是"更近的一层"，它们靠混合盖在已有画面上。
 * 如果模型画在它们之后，玻璃已经把深度写进去了，模型里位于玻璃后面的部分会被深度测试整片剔掉，
 * 表现就是"透过玻璃看不见人"。
 */
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {
    @WrapOperation(method = "executeClassicTransparency", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V"))
    private void tacticalview$beforeTranslucentTerrain(ChunkSectionsToRender instance, ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler, GpuTextureView atlas, boolean renderWireframeTerrain, Operation<Void> original) {
        TacticalRenderer.getInstance().draw(renderPass);
        original.call(instance, group, renderPass, sampler, atlas, renderWireframeTerrain);
    }
}
