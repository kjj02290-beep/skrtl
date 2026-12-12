package com.kaiian.mineralcave;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.common.MinecraftForge;

@Mod(MineralCaveEventMod.MOD_ID)
public class MineralCaveEventMod {
    public static final String MOD_ID = "mineralcave";

    public MineralCaveEventMod() {
        MinecraftForge.EVENT_BUS.register(MineralCaveEvents.class);
    }
}
