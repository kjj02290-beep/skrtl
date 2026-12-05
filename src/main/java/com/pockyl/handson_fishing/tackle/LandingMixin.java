package com.example.handsonmns.mixin;

import java.util.ArrayList;
import java.util.List;

import com.pockyl.handson_fishing.rod.RodItem;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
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
 * vanilla ItemFishedEvent. Forwarding the catch lets Mine and Slash run its
 * normal Fishing profession progression, including profession-tool XP.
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

        // Hands-On Fishing uses its own tackle entity and does not always
        // create the vanilla player's FishingHook. Mine and Slash only needs
        // ItemFishedEvent#getEntity() to resolve the player, so use an
        // unspawned hook owned by this player when no vanilla hook exists.
        FishingHook hook = player.fishing;
        if (hook == null) {
            hook = new FishingHook(player, player.level(), 0, 0);
        }

        // A fresh list prevents listeners from mutating Hands-On Fishing's list.
        ItemFishedEvent event = new ItemFishedEvent(
                new ArrayList<>(catches),
                0,
                hook
        );
        MinecraftForge.EVENT_BUS.post(event);
    }
}
