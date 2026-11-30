package com.shiroha.mmdskin.forge.register;

import com.shiroha.mmdskin.command.MmdSkinCommands;
import net.minecraftforge.event.RegisterCommandsEvent;

public final class ModelStateCommands {
    private ModelStateCommands() {}

    public static void register(RegisterCommandsEvent event) {
        MmdSkinCommands.register(event.getDispatcher());
    }
}
