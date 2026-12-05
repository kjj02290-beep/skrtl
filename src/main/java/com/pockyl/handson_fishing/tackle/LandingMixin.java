package com.example.handsonmns.mixin;

import java.util.ArrayList;
import java.util.List;

import com.pockyl.handson_fishing.rod.RodItem;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.util.RandomSource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.ItemFishedEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hands-On Fishing resolves catches in Landing.give rather than posting the
 * vanilla ItemFishedEvent. Re-posting that Forge event lets Mine and Slash's
 * existing Fishing profession handler award profession XP, bonus loot and
 * native fishing-tool XP/affixes.
 */
@Mixin(targets = "com.pockyl.handson_fishing.tackle.Landing", remap = false)
public abstract class LandingMixin {
    @Inject(method = "give", at = @At("RETURN"), remap = false)
    private static void handsonmns$forwardCatch(
            Player player,
            List<ItemStack> catches,
            List<ItemStack> bonusDrops,
            RandomSource random,
            CallbackInfo ci) {
        if (!(player instanceof ServerPlayer) || player.level().isClientSide) {
            return;
        }
        if (catches == null || catches.isEmpty()) {
            return;
        }

        ItemStack rod = player.getMainHandItem();
        if (!(rod.getItem() instanceof RodItem)) {
            rod = player.getOffhandItem();
        }
        if (rod.isEmpty() || !(rod.getItem() instanceof RodItem)) {
            return;
        }

        // Forge 1.20.1 expects (drops, rodDamage, fishingHook), not (player, drops, rodDamage).
        // The vanilla hook may be absent when the custom fishing flow resolves a catch.
        if (player.fishing == null) {
            return;
        }

        // A fresh list prevents listeners from mutating Hands-On Fishing's list.
        ItemFishedEvent event = new ItemFishedEvent(
                new ArrayList<>(catches),
                0,
                player.fishing
        );
        MinecraftForge.EVENT_BUS.post(event);
    }
}
