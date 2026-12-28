package com.shiroha.mmdskin.fabric.register;

import com.shiroha.mmdskin.api.BodyPreview;
import com.shiroha.mmdskin.player.sync.BodyPreviewClient;
import com.mojang.blaze3d.platform.InputConstants;
import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.fabric.config.ModConfigScreen;
import com.shiroha.mmdskin.fabric.maid.MaidCompatMixinPlugin;
import com.shiroha.mmdskin.fabric.network.MmdSkinNetworkPack;
import com.shiroha.mmdskin.mixin.fabric.KeyMappingAccessor;
import com.shiroha.mmdskin.render.entity.EntityRenderFactory;
import com.shiroha.mmdskin.ui.wheel.ConfigWheelScreen;
import com.shiroha.mmdskin.ui.wheel.ThirdPersonCameraScreen;
import com.shiroha.mmdskin.fabric.config.MmdSkinConfig;
import com.shiroha.mmdskin.util.KeyMappingUtil;
import java.io.File;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.KeyMapping;
import com.shiroha.mmdskin.player.render.ModelGrabController;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.EntityType;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.glfw.GLFW;

/**
 * Fabric 客户端注册入口
 * 保留平台入口、按键/渲染注册与接收端挂接
 */
@Environment(EnvType.CLIENT)
public class MmdSkinRegisterClient {
    static final Logger logger = LogManager.getLogger();

    private static final FabricClientNetworkBindings NETWORK_BINDINGS = new FabricClientNetworkBindings();

    static KeyMapping keyConfigWheel = new KeyMapping("key.mmdskin.config_wheel",
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_ALT, "key.categories.mmdskin");

    static KeyMapping keyMaidConfigWheel = new KeyMapping("key.mmdskin.maid_config_wheel",
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, "key.categories.mmdskin");

    static final KeyMapping keyActionWheel = new KeyMapping("key.mmdskin.action_wheel",
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.categories.mmdskin");

    static final KeyMapping[] keyQuickModels = new KeyMapping[4];
    static final KeyMapping keyMaterialVisibility = new KeyMapping("key.mmdskin.material_visibility",
            InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), "key.categories.mmdskin");
    static {
        for (int i = 0; i < 4; i++) {
            keyQuickModels[i] = new KeyMapping("key.mmdskin.quick_model_" + (i + 1),
                InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), "key.categories.mmdskin");
        }
    }

    private static final FabricClientRuntimeHooks RUNTIME_HOOKS =
        new FabricClientRuntimeHooks(keyConfigWheel, keyMaidConfigWheel, keyActionWheel, keyQuickModels);

    public static void Register() {
        Minecraft MCinstance = Minecraft.getInstance();

        KeyMappingUtil.setBoundKeyGetter(k -> {
            if (k instanceof KeyMappingAccessor accessor) {
                return accessor.mmd$getBoundKey();
            }
            return InputConstants.UNKNOWN;
        });

        KeyBindingHelper.registerKeyBinding(keyConfigWheel);
        KeyBindingHelper.registerKeyBinding(keyActionWheel);
        KeyBindingHelper.registerKeyBinding(keyMaterialVisibility);
        KeyBindingHelper.registerKeyBinding(ModelGrabController.MOUSE);
        KeyBindingHelper.registerKeyBinding(com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.OPEN);
        KeyBindingHelper.registerKeyBinding(ModelGrabController.VR_MAIN);
        KeyBindingHelper.registerKeyBinding(ModelGrabController.VR_OFF);
        if (MaidCompatMixinPlugin.isMaidModLoaded()) {
            KeyBindingHelper.registerKeyBinding(keyMaidConfigWheel);
        }
        for (KeyMapping keyQuickModel : keyQuickModels) {
            KeyBindingHelper.registerKeyBinding(keyQuickModel);
        }

        ConfigWheelScreen.setModSettingsScreenFactory(() -> ModConfigScreen.create(null));
        ConfigWheelScreen.setCameraScreenFactory(() -> new ThirdPersonCameraScreen(MmdSkinConfig.getData(), MmdSkinConfig::save));
        var control = com.shiroha.mmdskin.fabric.network.PresentationNetwork.CONTROL;
        var assets = com.shiroha.mmdskin.fabric.network.PresentationNetwork.ASSETS;
        var sceneLayout = com.shiroha.mmdskin.fabric.network.PresentationNetwork.SCENE;
        ClientPlayNetworking.registerGlobalReceiver(sceneLayout, (client, handler, in, response) -> {
            var layout = com.shiroha.mmdskin.scene.ScenePlacement.read(in);
            client.execute(() -> com.shiroha.mmdskin.scene.client.SceneModelManager.getInstance().receive(layout));
        });
        com.shiroha.mmdskin.scene.client.SceneModelManager.bindNetwork(model -> {
            if (!ClientPlayNetworking.canSend(sceneLayout)) return false;
            var out = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
            out.writeUtf(model, 240);
            ClientPlayNetworking.send(sceneLayout, out);
            return true;
        });
        ClientPlayNetworking.registerGlobalReceiver(control, (client, handler, in, response) -> {
            var packet = com.shiroha.mmdskin.player.sync.PresentationPacket.read(in);
            client.execute(() -> com.shiroha.mmdskin.player.sync.PresentationClient.receive(packet));
        });
        ClientPlayNetworking.registerGlobalReceiver(assets, (client, handler, in, response) -> {
            var packet = com.shiroha.mmdskin.player.sync.PresentationAssetPacket.read(in);
            client.execute(() -> com.shiroha.mmdskin.player.sync.PresentationClient.receive(packet));
        });
        com.shiroha.mmdskin.player.sync.PresentationClient.bind(packet -> {
            var out = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
            packet.write(out);
            ClientPlayNetworking.send(control, out);
        }, packet -> {
            var out = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
            packet.write(out);
            ClientPlayNetworking.send(assets, out);
        });
        NETWORK_BINDINGS.register(MCinstance);
        var guideChannel = com.shiroha.mmdskin.fabric.network.PresentationNetwork.PULL_GUIDES;
        ClientPlayNetworking.registerGlobalReceiver(guideChannel, (client, handler, in, response) -> {
            var reply = com.shiroha.mmdskin.api.BodyPullGuides.Reply.read(in);
            client.execute(() -> com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.receivePullGuides(reply));
        });
        com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.bindPullGuides(request -> {
            if (!ClientPlayNetworking.canSend(guideChannel)) return false;
            var out = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
            request.write(out);
            ClientPlayNetworking.send(guideChannel, out);
            return true;
        });
        var watchChannel = com.shiroha.mmdskin.fabric.network.PresentationNetwork.BODY_WATCH;
        ClientPlayNetworking.registerGlobalReceiver(watchChannel, (client, handler, in, response) -> {
            var decision = com.shiroha.mmdskin.api.BodyContactWatch.Decision.read(in);
            client.execute(() -> com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.receiveContactWatch(decision));
        });
        com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.bindContactWatch(request -> {
            if (!ClientPlayNetworking.canSend(watchChannel)) return false;
            var out = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
            request.write(out);
            ClientPlayNetworking.send(watchChannel, out);
            return true;
        });
        var bodyChannel = com.shiroha.mmdskin.fabric.network.PresentationNetwork.BODY;
        var previewChannel = com.shiroha.mmdskin.fabric.network.PresentationNetwork.PREVIEW;
        ClientPlayNetworking.registerGlobalReceiver(previewChannel, (client, handler, in, response) -> {
            var update = BodyPreview.Update.read(in);
            client.execute(() -> BodyPreviewClient.receive(update));
        });
        BodyPreviewClient.bind(request -> {
            if (MCinstance.getConnection() == null || !ClientPlayNetworking.canSend(previewChannel)) return false;
            var out = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
            request.write(out);
            ClientPlayNetworking.send(previewChannel, out);
            return true;
        });
        var editChannel = com.shiroha.mmdskin.fabric.network.PresentationNetwork.MORPH_EDIT;
        ClientPlayNetworking.registerGlobalReceiver(editChannel, (client, handler, in, response) -> {
            var reply = MorphEdit.Reply.read(in);
            client.execute(() -> MorphEditClient.receive(reply));
        });
        MorphEditClient.bind(() -> {
            if (MCinstance.getConnection() == null) return MorphEditClient.Mode.LOCAL;
            if (ClientPlayNetworking.canSend(editChannel)) return MorphEditClient.Mode.SERVER;
            return ClientPlayNetworking.canSend(bodyChannel) || ClientPlayNetworking.canSend(control)
                    ? MorphEditClient.Mode.READ_ONLY : MorphEditClient.Mode.LOCAL;
        }, request -> {
            if (MCinstance.getConnection() == null || !ClientPlayNetworking.canSend(editChannel)) return false;
            var out = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
            request.write(out);
            ClientPlayNetworking.send(editChannel, out);
            return true;
        });
        ClientPlayNetworking.registerGlobalReceiver(bodyChannel, (client, handler, in, response) -> {
            if (in.readBoolean()) {
                var decision = com.shiroha.mmdskin.api.BodyInteractionApi.GestureDecision.read(in);
                client.execute(() -> com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.receiveGestureDecision(decision));
            } else {
                var feedback = com.shiroha.mmdskin.api.BodyInteractionApi.PullFeedback.read(in);
                client.execute(() -> com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.receivePullFeedback(feedback));
            }
        });
        com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.bindTransport(sample -> {
            var channel = bodyChannel;
            if (!ClientPlayNetworking.canSend(channel)) return;
            var out = net.fabricmc.fabric.api.networking.v1.PacketByteBufs.create();
            sample.write(out);
            ClientPlayNetworking.send(channel, out);
        });
        RUNTIME_HOOKS.register(MCinstance);

        File[] modelDirs = new File(MCinstance.gameDirectory, "3d-skin").listFiles();
        if (modelDirs != null) {
            for (File i : modelDirs) {
                if (!i.getName().startsWith("EntityPlayer") && !i.getName().equals("DefaultAnim") && !i.getName().equals("Shader")) {
                    String mcEntityName = i.getName().replace('.', ':');
                    if (EntityType.byString(mcEntityName).isPresent()) {
                        EntityRendererRegistry.register(EntityType.byString(mcEntityName).get(), new EntityRenderFactory<>(mcEntityName));
                    } else {
                        logger.warn(mcEntityName + " 实体不存在，跳过渲染注册");
                    }
                }
            }
        }

        ClientPlayNetworking.registerGlobalReceiver(MmdSkinRegisterCommon.SKIN_S2C, (client, handler, buf, responseSender) -> {
            FriendlyByteBuf copiedBuf = new FriendlyByteBuf(buf.copy());
            client.execute(() -> {
                MmdSkinNetworkPack.doInClient(copiedBuf);
                copiedBuf.release();
            });
        });
    }
}
