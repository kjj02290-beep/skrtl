package com.kaiian.mineralcave;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Client-side visual scaling for regular Amethyst Crabs in the mineral cave.
 * Rare crabs retain their original size.
 */
@Mod.EventBusSubscriber(modid = MineralCaveEventMod.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MineralCaveClientEvents {
    private static final ResourceLocation CRAB_ID = new ResourceLocation("cataclysm", "amethyst_crab");
    private static final ResourceLocation CAVE_ID = new ResourceLocation("mineralcave", "mineral_cave");

    private MineralCaveClientEvents() {}

    @SubscribeEvent
    public static void onRenderLiving(RenderLivingEvent.Pre<?, ?> event) {
        LivingEntity entity = event.getEntity();
        if (!BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).equals(CRAB_ID)) return;
        if (!entity.level().dimension().location().equals(CAVE_ID)) return;
        if (entity.hasCustomName() && "희귀 자수정 게".equals(entity.getCustomName().getString())) return;

        PoseStack poseStack = event.getPoseStack();
        poseStack.scale(0.5F, 0.5F, 0.5F);
    }
}
