package com.shiroha.mmdskin.ui.selector.adapter;

import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.stage.client.StageClientRuntime;
import com.shiroha.mmdskin.ui.selector.port.ModelSelectionRuntimeGateway;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** 文件职责：在本地玩家切换模型后刷新对应仓储条目。 */
public class DefaultModelSelectionRuntimeGateway implements ModelSelectionRuntimeGateway {
    @Override
    public void afterLocalModelSelection(String modelName) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }

        minecraft.gui.setOverlayMessage(UIConstants.DEFAULT_MODEL_NAME.equals(modelName)
                ? Component.translatable("message.mmdskin.quick_model.reset")
                : Component.translatable("message.mmdskin.quick_model.switched", modelName), false);
        ClientRenderRuntime.get().modelRepository().reloadSubject(ModelRequestKey.player(minecraft.player, modelName));
        StageClientRuntime.get().playbackRuntime().requestLocalModelRebind();
    }
}
