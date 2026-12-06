package tacticalview.fabric.render;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * 往本地聊天栏打一行字（只有自己看得到，不发给服务器）。
 * 整个模组里唯一直接用到聊天 API 的地方；如果 26.x 里这个方法改了名，只需要改这一行。
 */
public final class TvChat {
    private TvChat() {}

    public static void print(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendSystemMessage(Component.literal(message));
        }
    }
}
