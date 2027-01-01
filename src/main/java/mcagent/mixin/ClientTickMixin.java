/*
 * mc-agent — 客户端 tick 钩子
 * 作者：一个不愿透露的初中生
 *
 * 只进客户端的 mixin（在 mcagent.mixins.json 的 "client" 段里），专服不加载。
 * require = 0：万一映射对不上，只让设置界面失效，绝不崩游戏。
 */

package mcagent.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ClientTickMixin {

    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void mcagent$tick(CallbackInfo ci) {
        try {
            mcagent.McAgentClient.onTick((Minecraft) (Object) this);
        } catch (Throwable t) {
            /* 设置界面永远不能影响游戏主循环 */
        }
        try {
            mcagent.ShadowLogger.onTick((Minecraft) (Object) this);
        } catch (Throwable t) {
            /* 影子采集同样不允许影响主循环 */
        }
    }
}
