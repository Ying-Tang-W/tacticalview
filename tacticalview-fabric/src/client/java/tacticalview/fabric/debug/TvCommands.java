package tacticalview.fabric.debug;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;
import tacticalview.core.debug.DebugConsole;
import tacticalview.fabric.render.PbrModelRenderer;

/**
 * 客户端调试指令 /tv ...（纯客户端，不发给服务器）。
 * 解析和逻辑都在 core 的 {@link DebugConsole} 里，这里只负责注册 Brigadier 节点、把参数原样转交、显示结果，
 * 所以只依赖 Fabric 的 ClientCommandRegistrationCallback / FabricClientCommandSource 两个类型。
 */
public final class TvCommands {
    private TvCommands() {}

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                LiteralArgumentBuilder.<FabricClientCommandSource>literal("tv")
                        .executes(ctx -> run(ctx.getSource(), ""))
                        .then(RequiredArgumentBuilder.<FabricClientCommandSource, String>argument("args", StringArgumentType.greedyString())
                                // 只补全第一个单词（指令名）
                                .suggests((ctx, builder) -> {
                                    String typed = builder.getRemaining();
                                    if (typed.indexOf(' ') < 0) {
                                        for (String name : DebugConsole.COMMANDS) {
                                            if (name.startsWith(typed.toLowerCase())) {
                                                builder.suggest(name);
                                            }
                                        }
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> run(ctx.getSource(), StringArgumentType.getString(ctx, "args"))))));
    }

    private static int run(FabricClientCommandSource source, String args) {
        DebugConsole console = new DebugConsole(
                PbrModelRenderer.getInstance().player(),
                PbrModelRenderer.getInstance().settings(),
                PbrModelRenderer.getInstance()::info);
        for (String line : console.execute(args)) {
            source.sendFeedback(Component.literal(line));
        }
        return 1;
    }
}
