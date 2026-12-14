package com.kaiian.mineralcave;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraft.commands.Commands;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

public final class MineralCaveEvents {
    private static final ResourceKey<Level> CAVE_DIMENSION =
            ResourceKey.create(Registries.DIMENSION, new ResourceLocation("mineralcave", "mineral_cave"));
    private static final TagKey<net.minecraft.world.level.block.Block> ORES =
            TagKey.create(Registries.BLOCK, new ResourceLocation("forge", "ores"));
    private static final ResourceLocation CRAB_ID = new ResourceLocation("cataclysm", "amethyst_crab");

    // 광석 블록을 캘 때마다 1/100 확률 (1%)
    private static final int PORTAL_CHANCE_DENOMINATOR = 100;
    private static final long PORTAL_WAIT_TICKS = 20L * 60L;
    private static final long JOIN_WINDOW_TICKS = 20L * 20L;
    private static final long COUNTDOWN_TICKS = 20L * 3L;
    private static final long EVENT_DURATION_TICKS = 20L * 60L;
    private static final long END_SCREEN_TICKS = 20L;

    // 161x161 playable dungeon, surrounded by an invisible-from-inside bedrock shell.
    private static final int ARENA_MIN = -80;
    private static final int ARENA_MAX = 80;
    private static final int SHELL_MIN = -82;
    private static final int SHELL_MAX = 82;
    private static final int FLOOR_Y = 80;
    private static final int ROOM_MIN_Y = 81;
    private static final int ROOM_MAX_Y = 99;
    private static final int CEILING_Y = 100;
    private static final int[][] CHAMBER_CENTERS = {
            { -52, -50 }, { 0, -54 }, { 52, -50 },
            { -56, 0 },   { 0, 0 },   { 56, 0 },
            { -52, 50 },  { 0, 54 },  { 52, 50 }
    };

    private static PortalState portal;
    private static EventState activeEvent;
    private static final Map<UUID, ReturnPoint> PENDING_RETURNS = new HashMap<>();
    private static final Random RANDOM = new Random();
    private static final Set<BlockPos> MINING_ALLOWED_ORES = new HashSet<>();
    private static boolean mineAndSlashWarningShown;

    private MineralCaveEvents() {}

    @SubscribeEvent
    public static void onOreBroken(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!event.getState().is(ORES)) return;
        if (portal != null || activeEvent != null) return;
        if (!level.dimension().equals(Level.OVERWORLD)) return;
        if (RANDOM.nextInt(PORTAL_CHANCE_DENOMINATOR) != 0) return;

        createPortal(level, event.getPos().above());
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("mineralcave")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.literal("spawn")
                                .executes(context -> {
                                    var source = context.getSource();
                                    ServerLevel level = source.getLevel();
                                    if (!level.dimension().equals(Level.OVERWORLD)) {
                                        source.sendFailure(Component.literal("이 명령어는 오버월드에서만 사용할 수 있습니다."));
                                        return 0;
                                    }
                                    if (portal != null || activeEvent != null) {
                                        source.sendFailure(Component.literal("이미 포탈이 있거나 광물 동굴 이벤트가 진행 중입니다."));
                                        return 0;
                                    }
                                    BlockPos pos = BlockPos.containing(source.getPosition()).above();
                                    createPortal(level, pos);
                                    source.sendSuccess(() -> Component.literal(
                                            "광물 동굴 포탈을 소환했습니다. 위치: " +
                                                    pos.getX() + ", " + pos.getY() + ", " + pos.getZ()), true);
                                    return 1;
                                }))
        );
    }

    private static void createPortal(ServerLevel level, BlockPos pos) {
        if (portal != null || activeEvent != null) return;
        long chunkKey = ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
        LongSet forced = level.getForcedChunks();
        boolean alreadyForced = forced.contains(chunkKey);
        level.setChunkForced(pos.getX() >> 4, pos.getZ() >> 4, true);
        portal = new PortalState(level, pos.immutable(), level.getGameTime() + PORTAL_WAIT_TICKS, alreadyForced);
        announce(level, pos, "희귀한 광물 포탈이 생성되었습니다! 밝게 빛나는 보라색 입구를 찾으세요.");
    }

    @SubscribeEvent
    public static void onCaveBlockBreak(BlockEvent.BreakEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !level.dimension().equals(CAVE_DIMENSION)) return;
        // Only the ore blocks generated by this event can be mined.
        if (!MINING_ALLOWED_ORES.contains(event.getPos().immutable())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onCaveBlockPlace(BlockEvent.EntityPlaceEvent event) {
        if (event.getLevel() instanceof ServerLevel level && level.dimension().equals(CAVE_DIMENSION)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        MinecraftServer server = event.getServer();
        long now = server.overworld().getGameTime();

        if (portal != null) {
            if (!portal.started && now >= portal.expiresAt) {
                removePortal();
            } else if (!portal.closed) {
                showPortalParticles();
                detectEntrants(server, now);
            }
        }

        if (activeEvent != null) {
            tickEvent(server, now);
        }
    }

    private static void detectEntrants(MinecraftServer server, long now) {
        if (portal == null || portal.closed) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.level() != portal.level) continue;
            if (player.distanceToSqr(portal.pos.getX() + 0.5, portal.pos.getY() + 0.5, portal.pos.getZ() + 0.5) > 3.0) continue;
            if (portal.started && now > portal.joinUntil) continue;
            if (portal.participants.containsKey(player.getUUID())) continue;

            if (!BuiltInRegistries.ENTITY_TYPE.containsKey(CRAB_ID)) {
                player.displayClientMessage(Component.literal("Cataclysm의 자수정 게(cataclysm:amethyst_crab)를 찾을 수 없습니다."), false);
                removePortal();
                return;
            }
            ServerLevel cave = server.getLevel(CAVE_DIMENSION);
            if (cave == null) {
                player.displayClientMessage(Component.literal(
                        "광물 동굴 차원이 등록되지 않았습니다. 서버를 완전히 재시작하고 모드 설치 및 서버 로그를 확인하세요."
                ), false);
                // 차원이 없는 상태에서 매 틱마다 오류 메시지가 반복되지 않도록 입구를 닫습니다.
                removePortal();
                return;
            }

            portal.participants.put(player.getUUID(), ReturnPoint.capture(player));
            if (!portal.started) {
                portal.started = true;
                portal.joinUntil = now + JOIN_WINDOW_TICKS;
                portal.countdownEndsAt = now + COUNTDOWN_TICKS;
                CaveVariant variant = CaveVariant.random(RANDOM);
                activeEvent = new EventState(portal, portal.countdownEndsAt + EVENT_DURATION_TICKS, variant);
                prepareCave(cave, variant);
                broadcast(portal, "이번 동굴: " + variant.displayName + " / 난이도: " + variant.difficultyName);
                broadcast(portal, "광물 동굴 이벤트가 시작됩니다!");
            } else {
                broadcast(portal, player.getName().getString() + "님이 광물 동굴에 합류했습니다!");
            }

            player.teleportTo(cave, 0.5, 81.0, 0.5, player.getYRot(), player.getXRot());
            showTitle(player, "광물 동굴", "잠시 후 몬스터가 나타납니다.");
        }
    }

    private static void tickEvent(MinecraftServer server, long now) {
        EventState state = activeEvent;
        if (state == null) return;

        if (portal != null && !portal.closed && now >= portal.joinUntil) {
            removePortal();
        }

        if (!state.spawned) {
            long ticksLeft = state.portal.countdownEndsAt - now;
            if (ticksLeft <= 0) {
                spawnCrabs(server, state);
                state.spawned = true;
                broadcast(state.portal, "자수정 게 46마리가 동굴 곳곳에 나타났습니다! 60초 동안 탐험하세요!");
            } else if (ticksLeft % 20 == 0) {
                String number = String.valueOf(Math.max(1, ticksLeft / 20));
                for (UUID id : state.portal.participants.keySet()) {
                    ServerPlayer player = server.getPlayerList().getPlayer(id);
                    if (player != null) showTitle(player, number, "준비하세요!");
                }
            }
            return;
        }

        // Keep the end card visible briefly before returning everyone to their own entry point.
        if (state.ending) {
            if (now >= state.endingEndsAt) finishEvent(server);
            return;
        }

        long remaining = state.endsAt - now;
        if (remaining <= 0) {
            state.ending = true;
            state.endingEndsAt = now + END_SCREEN_TICKS;
            for (UUID id : state.portal.participants.keySet()) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null && player.level().dimension().equals(CAVE_DIMENSION)) {
                    showCenterTitle(player, "종료!", "원래 위치로 돌아갑니다.");
                    player.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 1.0F, 0.8F);
                }
            }
            return;
        }

        int seconds = (int) Math.ceil(remaining / 20.0);
        // Show the remaining exploration time continuously in the action bar.
        if (seconds != state.lastTimerDisplaySecond) {
            state.lastTimerDisplaySecond = seconds;
            String clock = String.format("%02d:%02d", seconds / 60, seconds % 60);
            for (UUID id : state.portal.participants.keySet()) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null && player.level().dimension().equals(CAVE_DIMENSION)) {
                    player.connection.send(new ClientboundSetActionBarTextPacket(
                            Component.literal("광물 동굴 탐험 남은 시간: " + clock)));
                }
            }
        }
        if (seconds >= 1 && seconds <= 5 && seconds != state.lastCountdownSecond) {
            state.lastCountdownSecond = seconds;
            for (UUID id : state.portal.participants.keySet()) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null && player.level().dimension().equals(CAVE_DIMENSION)) {
                    showCenterTitle(player, seconds + "초 남았습니다!", "곧 광물 동굴 탐험이 종료됩니다.");
                    player.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 0.8F, 1.2F);
                }
            }
        }
    }

    private static void spawnCrabs(MinecraftServer server, EventState state) {
        ServerLevel cave = server.getLevel(CAVE_DIMENSION);
        if (cave == null) return;
        EntityType<?> crabType = BuiltInRegistries.ENTITY_TYPE.get(CRAB_ID);
        if (crabType == EntityType.PIG) {
            broadcast(state.portal, "Cataclysm의 자수정 게를 찾을 수 없습니다. Cataclysm 설치를 확인하세요.");
            return;
        }

        // The arena is four times the floor area, so double the event group and
        // distribute it among the nine cavern chambers instead of one central cluster.
        for (int i = 0; i < 46; i++) {
            Entity entity = crabType.create(cave);
            if (!(entity instanceof Mob mob)) continue;
            BlockPos spawnPos = randomMobSpawnPosition(i);
            mob.moveTo(spawnPos.getX() + 0.5, FLOOR_Y + 1.0, spawnPos.getZ() + 0.5,
                    RANDOM.nextFloat() * 360.0F, 0.0F);

            boolean rare = i >= 40;
            double health = rare ? 200.0 : 50.0;
            mob.getPersistentData().putBoolean("MineralCaveEventMob", true);
            mob.getPersistentData().putBoolean("MineralCaveRareMob", rare);
            mob.setPersistenceRequired();
            if (rare) {
                mob.setCustomName(Component.literal("희귀 자수정 게"));
                mob.setCustomNameVisible(true);
            }
            if (cave.addFreshEntity(mob)) {
                state.mobIds.add(mob.getUUID());
                setMineAndSlashCommonRarity(mob);
                AttributeInstance maxHealth = mob.getAttribute(Attributes.MAX_HEALTH);
                if (maxHealth != null) {
                    maxHealth.setBaseValue(health);
                    mob.setHealth((float) health);
                }
                if (rare) mob.addEffect(new MobEffectInstance(MobEffects.GLOWING, 20 * 60 * 5, 0, false, true));
            }
        }
    }

    private static void setMineAndSlashCommonRarity(Entity entity) {
        try {
            Class<?> loadClass = Class.forName("com.robertx22.mine_and_slash.uncommon.datasaving.Load");
            java.lang.reflect.Method unitMethod = loadClass.getMethod("Unit", Entity.class);
            Object entityData = unitMethod.invoke(null, entity);
            if (entityData == null) return;

            java.lang.reflect.Method setRarity = entityData.getClass().getMethod("setRarity", String.class);
            setRarity.invoke(entityData, "common");

            // Clear any affixes that may have been rolled before the rarity override,
            // then roll the affix data using the Common mob-rarity definition.
            Object commonRarity = entityData.getClass().getMethod("getMobRarity").invoke(entityData);
            Object affixData = entityData.getClass().getMethod("getAffixData").invoke(entityData);
            java.lang.reflect.Method randomizeAffixes = null;
            for (java.lang.reflect.Method method : affixData.getClass().getMethods()) {
                if (method.getName().equals("randomizeAffixes") && method.getParameterCount() == 1) {
                    randomizeAffixes = method;
                    break;
                }
            }
            if (randomizeAffixes != null && commonRarity != null) {
                randomizeAffixes.invoke(affixData, commonRarity);
            }

            java.lang.reflect.Method setEquipsChanged = entityData.getClass().getMethod("setEquipsChanged");
            setEquipsChanged.invoke(entityData);
        } catch (ClassNotFoundException ignored) {
            // Mine and Slash is an optional integration.
        } catch (Exception exception) {
            if (!mineAndSlashWarningShown) {
                mineAndSlashWarningShown = true;
                System.err.println("[MineralCaveEvent] Mine and Slash Common-rarity integration could not be applied. "
                        + "Check the installed Mine and Slash version. " + exception);
            }
        }
    }

    @SubscribeEvent
    public static void onCrabDrops(LivingDropsEvent event) {
        if (!(event.getEntity().level() instanceof ServerLevel level)) return;
        if (!event.getEntity().getPersistentData().getBoolean("MineralCaveEventMob")) return;

        boolean rare = event.getEntity().getPersistentData().getBoolean("MineralCaveRareMob");
        event.getDrops().clear();

        Item reward;
        int min;
        int max;
        switch (RANDOM.nextInt(7)) {
            case 0 -> { reward = Items.COAL; min = 16; max = 32; }
            case 1 -> { reward = Items.IRON_INGOT; min = 8; max = 16; }
            case 2 -> { reward = Items.GOLD_INGOT; min = 4; max = 8; }
            case 3 -> { reward = Items.DIAMOND; min = 1; max = 3; }
            case 4 -> { reward = Items.EMERALD; min = 2; max = 5; }
            case 5 -> { reward = Items.REDSTONE; min = 16; max = 32; }
            default -> { reward = Items.LAPIS_LAZULI; min = 16; max = 32; }
        }
        if (rare) {
            if (reward == Items.COAL || reward == Items.REDSTONE || reward == Items.LAPIS_LAZULI) {
                min = 64; max = 128;
            } else if (reward == Items.IRON_INGOT) {
                min = 32; max = 64;
            } else if (reward == Items.GOLD_INGOT) {
                min = 16; max = 32;
            } else if (reward == Items.DIAMOND) {
                min = 4; max = 8;
            } else if (reward == Items.EMERALD) {
                min = 8; max = 16;
            }
        }
        int count = min + RANDOM.nextInt(max - min + 1);
        int maxStack = reward.getMaxStackSize();
        while (count > 0) {
            int stackSize = Math.min(count, maxStack);
            ItemEntity drop = new ItemEntity(level, event.getEntity().getX(), event.getEntity().getY(),
                    event.getEntity().getZ(), new ItemStack(reward, stackSize));
            drop.setDefaultPickUpDelay();
            level.addFreshEntity(drop);
            count -= stackSize;
        }
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        ReturnPoint point = PENDING_RETURNS.remove(player.getUUID());
        if (point == null && activeEvent != null) point = activeEvent.portal.participants.get(player.getUUID());
        if (point == null) point = ReturnPoint.readFromPlayer(player);
        if (point == null) return;
        ReturnPoint destination = point;
        MinecraftServer server = player.getServer();
        if (server != null) server.execute(() -> destination.teleport(player));
    }

    private static void prepareCave(ServerLevel cave, CaveVariant variant) {
        // Empty old chest inventories before replacing blocks, preventing reset drops.
        clearCaveMobsAndDrops(cave);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int x = SHELL_MIN; x <= SHELL_MAX; x++) {
            for (int z = SHELL_MIN; z <= SHELL_MAX; z++) {
                for (int y = 78; y <= 102; y++) {
                    boolean shell = Math.abs(x) == SHELL_MAX || Math.abs(z) == SHELL_MAX
                            || y == 78 || y == 79 || y == 101 || y == 102;
                    cursor.set(x, y, z);
                    if (shell) cave.setBlock(cursor, Blocks.BEDROCK.defaultBlockState(), 2);
                    else if (y == FLOOR_Y) cave.setBlock(cursor, variant.floor.defaultBlockState(), 2);
                    else cave.setBlock(cursor, variant.wall.defaultBlockState(), 2);
                }
            }
        }

        int[][] radii = {
                {20,18},{21,19},{20,18},{19,21},{23,21},{19,21},{20,18},{21,19},{20,18}
        };
        for (int i = 0; i < CHAMBER_CENTERS.length; i++) {
            int[] c = CHAMBER_CENTERS[i];
            carveNaturalChamber(cave, c[0], c[1], radii[i][0], radii[i][1]);
        }

        for (int i = 0; i < CHAMBER_CENTERS.length; i++) {
            if (i == 4) continue;
            carveNaturalCorridor(cave, 0, 0, CHAMBER_CENTERS[i][0], CHAMBER_CENTERS[i][1]);
        }
        carveNaturalCorridor(cave,-52,-50,0,-54);
        carveNaturalCorridor(cave,0,-54,52,-50);
        carveNaturalCorridor(cave,-52,50,0,54);
        carveNaturalCorridor(cave,0,54,52,50);

        decorateNaturalCaves(cave, variant);

        int veinCount = 12 + RANDOM.nextInt(9) + variant.difficulty * 3;
        for (int i = 0; i < veinCount; i++) {
            BlockPos center = randomWalkableFloorPosition();
            var ore = chooseRareOre(variant.difficulty);
            int pieces = 2 + RANDOM.nextInt(3);
            for (int j = 0; j < pieces; j++) {
                int x = center.getX() + RANDOM.nextInt(3) - 1;
                int z = center.getZ() + RANDOM.nextInt(3) - 1;
                if (!isWalkableArea(x,z)) continue;
                cursor.set(x,FLOOR_Y,z);
                BlockPos orePos = cursor.immutable();
                cave.setBlock(orePos,ore.defaultBlockState(),2);
                MINING_ALLOWED_ORES.add(orePos);
            }
        }
        spawnTreasureChests(cave,variant);
    }

    private static void carveNaturalChamber(ServerLevel cave,int cx,int cz,int rx,int rz) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for(int x=cx-rx-2;x<=cx+rx+2;x++) for(int z=cz-rz-2;z<=cz+rz+2;z++) {
            if(!insideNaturalChamber(x,z,cx,cz,rx,rz)) continue;
            int ceiling=naturalCeilingHeight(x,z,cx,cz);
            for(int y=ROOM_MIN_Y;y<=ceiling;y++) {
                pos.set(x,y,z);
                cave.setBlock(pos,Blocks.AIR.defaultBlockState(),2);
            }
        }
    }

    private static void carveNaturalCorridor(ServerLevel cave,int sx,int sz,int ex,int ez) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int steps=Math.max(Math.abs(ex-sx),Math.abs(ez-sz));
        for(int step=0;step<=steps;step++) {
            double t=steps==0?0.0:(double)step/steps;
            int cx=(int)Math.round(sx+(ex-sx)*t+Math.sin(t*Math.PI*2.0)*2.5);
            int cz=(int)Math.round(sz+(ez-sz)*t+Math.cos(t*Math.PI*2.0)*2.5);
            int radius=4+(int)Math.round((Math.sin(step*0.19)+1.0)*1.5);
            int ceiling=88+(int)Math.round((Math.sin(step*0.11)+1.0)*3.0);
            for(int dx=-radius;dx<=radius;dx++) for(int dz=-radius;dz<=radius;dz++) {
                if(dx*dx+dz*dz>radius*radius) continue;
                int x=cx+dx,z=cz+dz;
                if(Math.abs(x)>=SHELL_MAX-2||Math.abs(z)>=SHELL_MAX-2) continue;
                for(int y=ROOM_MIN_Y;y<=ceiling;y++) {
                    pos.set(x,y,z);
                    cave.setBlock(pos,Blocks.AIR.defaultBlockState(),2);
                }
            }
        }
    }

    private static void decorateNaturalCaves(ServerLevel cave,CaveVariant variant) {
        BlockPos.MutableBlockPos pos=new BlockPos.MutableBlockPos();
        for(int i=0;i<CHAMBER_CENTERS.length;i++) {
            int cx=CHAMBER_CENTERS[i][0],cz=CHAMBER_CENTERS[i][1];

            // Richer themed floor dressing, distributed in irregular patches.
            for(int j=0;j<68;j++) {
                int x=cx+RANDOM.nextInt(35)-17,z=cz+RANDOM.nextInt(35)-17;
                if(!insideNaturalChamber(x,z,cx,cz,20,19)) continue;
                if(i==4&&x*x+z*z<100) continue;
                int feature=RANDOM.nextInt(8);
                if(feature<=2) {
                    pos.set(x,FLOOR_Y,z);
                    if(variant==CaveVariant.MOSS) cave.setBlock(pos,Blocks.MOSS_BLOCK.defaultBlockState(),2);
                    else if(variant==CaveVariant.AMETHYST) cave.setBlock(pos,Blocks.CALCITE.defaultBlockState(),2);
                    else if(variant==CaveVariant.DRIPSTONE) cave.setBlock(pos,Blocks.GRAVEL.defaultBlockState(),2);
                    else if(variant==CaveVariant.SCULK) cave.setBlock(pos,Blocks.SCULK.defaultBlockState(),2);
                    else cave.setBlock(pos,Blocks.BASALT.defaultBlockState(),2);
                } else if(feature==3) {
                    pos.set(x,FLOOR_Y+1,z);
                    cave.setBlock(pos,variant.accent.defaultBlockState(),2);
                } else if(feature==4&&variant==CaveVariant.MOSS) {
                    pos.set(x,FLOOR_Y+1,z);
                    cave.setBlock(pos,Blocks.MOSS_CARPET.defaultBlockState(),2);
                } else if(feature==5&&variant==CaveVariant.DRIPSTONE) {
                    pos.set(x,FLOOR_Y,z);
                    cave.setBlock(pos,Blocks.COBBLED_DEEPSLATE.defaultBlockState(),2);
                } else if(feature==6&&variant==CaveVariant.SCULK) {
                    pos.set(x,FLOOR_Y+1,z);
                    cave.setBlock(pos,Blocks.SCULK_VEIN.defaultBlockState(),2);
                } else if(feature==7&&variant==CaveVariant.MAGMA) {
                    pos.set(x,FLOOR_Y+1,z);
                    cave.setBlock(pos,Blocks.MAGMA_BLOCK.defaultBlockState(),2);
                }
            }

            // Add irregular mineral/biome patches to the chamber walls without narrowing paths.
            for(int j=0;j<34;j++) {
                double angle=RANDOM.nextDouble()*Math.PI*2.0;
                int radiusX=17+RANDOM.nextInt(3),radiusZ=16+RANDOM.nextInt(3);
                int wx=cx+(int)Math.round(Math.cos(angle)*radiusX);
                int wz=cz+(int)Math.round(Math.sin(angle)*radiusZ);
                int wy=ROOM_MIN_Y+2+RANDOM.nextInt(11);
                int patch=1+RANDOM.nextInt(4);
                for(int k=0;k<patch;k++) {
                    int px=wx+(RANDOM.nextInt(3)-1),py=wy+k,pz=wz+(RANDOM.nextInt(3)-1);
                    pos.set(px,py,pz);
                    if(!cave.getBlockState(pos).isAir()) continue;
                    net.minecraft.world.level.block.Block wallAccent =
                            variant==CaveVariant.MOSS ? (RANDOM.nextBoolean()?Blocks.MOSS_BLOCK:Blocks.ROOTED_DIRT) :
                            variant==CaveVariant.AMETHYST ? (RANDOM.nextBoolean()?Blocks.CALCITE:Blocks.AMETHYST_BLOCK) :
                            variant==CaveVariant.DRIPSTONE ? Blocks.DRIPSTONE_BLOCK :
                            variant==CaveVariant.SCULK ? (RANDOM.nextBoolean()?Blocks.SCULK:Blocks.SCULK_VEIN) :
                            (RANDOM.nextBoolean()?Blocks.BASALT:Blocks.BLACKSTONE);
                    cave.setBlock(pos,wallAccent.defaultBlockState(),2);
                }
            }

            // Dripstone caves: thick ceiling deposits and upward-growing floor formations.
            if(variant==CaveVariant.DRIPSTONE) {
                for(int j=0;j<13;j++) {
                    int x=cx+RANDOM.nextInt(25)-12,z=cz+RANDOM.nextInt(25)-12;
                    if(!insideNaturalChamber(x,z,cx,cz,20,19)) continue;
                    int ceiling=naturalCeilingHeight(x,z,cx,cz);
                    int length=2+RANDOM.nextInt(4);
                    for(int k=0;k<length;k++) {
                        pos.set(x,ceiling-k,z);
                        if(cave.getBlockState(pos).isAir())
                            cave.setBlock(pos,Blocks.DRIPSTONE_BLOCK.defaultBlockState(),2);
                    }
                }
                for(int j=0;j<9;j++) {
                    int x=cx+RANDOM.nextInt(25)-12,z=cz+RANDOM.nextInt(25)-12;
                    if(!insideNaturalChamber(x,z,cx,cz,20,19)) continue;
                    int height=1+RANDOM.nextInt(3);
                    for(int k=1;k<=height;k++) {
                        pos.set(x,FLOOR_Y+k,z);
                        if(cave.getBlockState(pos).isAir())
                            cave.setBlock(pos,Blocks.DRIPSTONE_BLOCK.defaultBlockState(),2);
                    }
                    pos.set(x,FLOOR_Y+height+1,z);
                    if(cave.getBlockState(pos).isAir())
                        cave.setBlock(pos,Blocks.POINTED_DRIPSTONE.defaultBlockState(),2);
                }
            }

            // Amethyst caves: crystal-like ceiling deposits and calcite/amethyst wall patches.
            if(variant==CaveVariant.AMETHYST) {
                for(int j=0;j<16;j++) {
                    int x=cx+RANDOM.nextInt(27)-13,z=cz+RANDOM.nextInt(27)-13;
                    if(!insideNaturalChamber(x,z,cx,cz,20,19)) continue;
                    int ceiling=naturalCeilingHeight(x,z,cx,cz);
                    pos.set(x,ceiling,z);
                    if(cave.getBlockState(pos).isAir())
                        cave.setBlock(pos,Blocks.AMETHYST_BLOCK.defaultBlockState(),2);
                    if(RANDOM.nextBoolean()) {
                        pos.set(x+1,ceiling,z);
                        if(cave.getBlockState(pos).isAir())
                            cave.setBlock(pos,Blocks.CALCITE.defaultBlockState(),2);
                    }
                }
                for(int j=0;j<24;j++) {
                    double angle=RANDOM.nextDouble()*Math.PI*2.0;
                    int x=cx+(int)Math.round(Math.cos(angle)*(15+RANDOM.nextInt(4)));
                    int z=cz+(int)Math.round(Math.sin(angle)*(14+RANDOM.nextInt(4)));
                    int y=ROOM_MIN_Y+3+RANDOM.nextInt(10);
                    pos.set(x,y,z);
                    if(cave.getBlockState(pos).isAir())
                        cave.setBlock(pos,Blocks.CALCITE.defaultBlockState(),2);
                    pos.set(x,y+1,z);
                    if(cave.getBlockState(pos).isAir()&&RANDOM.nextBoolean())
                        cave.setBlock(pos,Blocks.AMETHYST_BLOCK.defaultBlockState(),2);
                }
            }

            // More distinctive ceilings and light sources in every chamber.
            for(int j=0;j<5;j++) {
                int x=cx+RANDOM.nextInt(19)-9,z=cz+RANDOM.nextInt(19)-9;
                pos.set(x,naturalCeilingHeight(x,z,cx,cz),z);
                if(cave.getBlockState(pos).isAir())
                    cave.setBlock(pos,variant.light.defaultBlockState(),2);
            }
        }

        // Decorative pools: source water is completely enclosed by solid rims,
        // so it remains still instead of flowing into the walkways.
        for(int i=0;i<7;i++) {
            int x=RANDOM.nextInt(135)-67,z=RANDOM.nextInt(135)-67;
            if(!isWalkableArea(x,z)||(x*x+z*z<220)) continue;
            int width=2+RANDOM.nextInt(2),depth=2+RANDOM.nextInt(2);
            boolean clear=true;
            for(int dx=-1;dx<=width;dx++) for(int dz=-1;dz<=depth;dz++) {
                pos.set(x+dx,FLOOR_Y+1,z+dz);
                if(!cave.getBlockState(pos).isAir()) clear=false;
            }
            if(!clear) continue;
            for(int dx=-1;dx<=width;dx++) for(int dz=-1;dz<=depth;dz++) {
                boolean rim=dx==-1||dx==width||dz==-1||dz==depth;
                pos.set(x+dx,FLOOR_Y,z+dz);
                cave.setBlock(pos,Blocks.CLAY.defaultBlockState(),2);
                pos.set(x+dx,FLOOR_Y+1,z+dz);
                cave.setBlock(pos,rim?variant.wall.defaultBlockState():Blocks.WATER.defaultBlockState(),2);
            }
        }
    }

    private static int naturalCeilingHeight(int x,int z,int cx,int cz) {
        double wave=Math.sin(x*0.17+z*0.11)*2.5+Math.cos(z*0.15-x*0.09)*2.0;
        return Math.max(ROOM_MIN_Y+6,Math.min(ROOM_MAX_Y,91+(int)Math.round(wave)));
    }

    private static boolean insideNaturalChamber(int x,int z,int cx,int cz,int rx,int rz) {
        double nx=(double)(x-cx)/rx,nz=(double)(z-cz)/rz;
        double rough=Math.sin(x*0.19+z*0.13)*0.055+Math.cos(z*0.17-x*0.11)*0.045;
        return nx*nx+nz*nz<=1.0+rough;
    }

    private static boolean isWalkableArea(int x,int z) {
        for(int[] c:CHAMBER_CENTERS) if(insideNaturalChamber(x,z,c[0],c[1],20,19)) return true;
        for(int i=0;i<CHAMBER_CENTERS.length;i++) {
            if(i==4) continue;
            if(distanceToSegmentSquared(x,z,0,0,CHAMBER_CENTERS[i][0],CHAMBER_CENTERS[i][1])<=49.0) return true;
        }
        return distanceToSegmentSquared(x,z,-52,-50,0,-54)<=36.0
                ||distanceToSegmentSquared(x,z,0,-54,52,-50)<=36.0
                ||distanceToSegmentSquared(x,z,-52,50,0,54)<=36.0
                ||distanceToSegmentSquared(x,z,0,54,52,50)<=36.0;
    }

    private static double distanceToSegmentSquared(double x,double z,double x1,double z1,double x2,double z2) {
        double dx=x2-x1,dz=z2-z1,len=dx*dx+dz*dz;
        if(len==0.0) return (x-x1)*(x-x1)+(z-z1)*(z-z1);
        double t=Math.max(0.0,Math.min(1.0,((x-x1)*dx+(z-z1)*dz)/len));
        double px=x1+t*dx,pz=z1+t*dz;
        return (x-px)*(x-px)+(z-pz)*(z-pz);
    }

    private static BlockPos randomWalkableFloorPosition() {
        for(int i=0;i<500;i++) {
            int x=RANDOM.nextInt(157)-78,z=RANDOM.nextInt(157)-78;
            if(isWalkableArea(x,z)&&(x*x+z*z>100)) return new BlockPos(x,FLOOR_Y,z);
        }
        return new BlockPos(0,FLOOR_Y,0);
    }

    private static BlockPos randomMobSpawnPosition(int index) {
        int[] c=CHAMBER_CENTERS[index%CHAMBER_CENTERS.length];
        for(int i=0;i<100;i++) {
            int x=c[0]+RANDOM.nextInt(25)-12,z=c[1]+RANDOM.nextInt(25)-12;
            if(isWalkableArea(x,z)&&(x*x+z*z>64||index%CHAMBER_CENTERS.length!=4))
                return new BlockPos(x,FLOOR_Y,z);
        }
        return new BlockPos(c[0],FLOOR_Y,c[1]);
    }

    private static net.minecraft.world.level.block.Block chooseRareOre(int difficulty) {
        int roll = RANDOM.nextInt(100);
        if (difficulty == 0) {
            if (roll < 5) return Blocks.DIAMOND_ORE;
            if (roll < 15) return Blocks.EMERALD_ORE;
            if (roll < 40) return Blocks.GOLD_ORE;
            if (roll < 65) return Blocks.AMETHYST_BLOCK;
            return Blocks.LAPIS_ORE;
        }
        if (difficulty == 1) {
            if (roll < 18) return Blocks.DIAMOND_ORE;
            if (roll < 38) return Blocks.EMERALD_ORE;
            if (roll < 58) return Blocks.GOLD_ORE;
            if (roll < 80) return Blocks.AMETHYST_BLOCK;
            return Blocks.LAPIS_ORE;
        }
        if (roll < 35) return Blocks.DIAMOND_ORE;
        if (roll < 60) return Blocks.EMERALD_ORE;
        if (roll < 75) return Blocks.GOLD_ORE;
        if (roll < 95) return Blocks.AMETHYST_BLOCK;
        return Blocks.LAPIS_ORE;
    }

    private static void spawnTreasureChests(ServerLevel cave,CaveVariant variant) {
        int chestCount=2+variant.difficulty+RANDOM.nextInt(2);
        Set<BlockPos> placed=new HashSet<>();
        BlockPos.MutableBlockPos pos=new BlockPos.MutableBlockPos();
        for(int i=0;i<chestCount;i++) {
            int chamber=i%CHAMBER_CENTERS.length;
            if(chamber==4) chamber=5;
            int cx=CHAMBER_CENTERS[chamber][0],cz=CHAMBER_CENTERS[chamber][1];
            boolean created=false;
            for(int attempt=0;attempt<60&&!created;attempt++) {
                int x=cx+RANDOM.nextInt(17)-8,z=cz+RANDOM.nextInt(17)-8;
                if(!isWalkableArea(x,z)) continue;
                pos.set(x,FLOOR_Y+1,z);
                BlockPos chestPos=pos.immutable();
                if(!placed.add(chestPos)) continue;
                cave.setBlock(chestPos,Blocks.CHEST.defaultBlockState(),2);
                if(cave.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setItem(0,new ItemStack(Items.DIAMOND,1+RANDOM.nextInt(2+variant.difficulty)));
                    chest.setItem(1,new ItemStack(Items.EMERALD,2+RANDOM.nextInt(3+variant.difficulty*2)));
                    chest.setItem(2,new ItemStack(Items.GOLD_INGOT,4+RANDOM.nextInt(5+variant.difficulty*3)));
                    if(variant.difficulty>=1) chest.setItem(3,new ItemStack(Items.AMETHYST_SHARD,4+RANDOM.nextInt(5)));
                    if(variant.difficulty>=2) chest.setItem(4,new ItemStack(Items.NETHERITE_SCRAP,1));
                    chest.setChanged();
                    created=true;
                }
            }
        }
    }

    private static void clearCaveMobsAndDrops(ServerLevel cave) {
        AABB dungeonBounds = new AABB(-88.0,-64.0,-88.0,88.0,320.0,88.0);
        for(Mob mob:cave.getEntitiesOfClass(Mob.class,dungeonBounds)) mob.discard();

        // Clear chest inventories before overwriting their block entities during map reset.
        for(int x=-SHELL_MAX;x<=SHELL_MAX;x++) for(int z=-SHELL_MAX;z<=SHELL_MAX;z++)
            for(int y=78;y<=102;y++) {
                BlockPos pos=new BlockPos(x,y,z);
                if(cave.getBlockEntity(pos) instanceof ChestBlockEntity chest) {
                    chest.clearContent();
                    chest.setChanged();
                }
            }

        for(ItemEntity item:cave.getEntitiesOfClass(ItemEntity.class,dungeonBounds)) item.discard();
        MINING_ALLOWED_ORES.clear();
    }

    private static void showPortalParticles() {
        if (portal == null) return;
        ServerLevel level = portal.level;
        BlockPos pos = portal.pos;
        // 기존의 흐릿한 수평 입자 기둥 대신, 멀리서도 형태가 보이는 커다란 수직 타원형 입구를 표시합니다.
        if (level.getGameTime() % 2 != 0) return;

        double centerX = pos.getX() + 0.5;
        double centerY = pos.getY() + 1.4;
        double centerZ = pos.getZ() + 0.5;

        // 밝은 엔드 막대 입자와 보라색 포탈 입자로 타원 테두리를 만듭니다.
        for (int i = 0; i < 40; i++) {
            double angle = (Math.PI * 2.0 * i) / 40.0;
            double x = centerX + Math.cos(angle) * 1.55;
            double y = centerY + Math.sin(angle) * 2.15;
            level.sendParticles(ParticleTypes.END_ROD, x, y, centerZ,
                    1, 0.025, 0.025, 0.025, 0.005);
            level.sendParticles(ParticleTypes.PORTAL, x, y, centerZ,
                    3, 0.07, 0.08, 0.07, 0.035);
        }

        // 입구 안쪽에도 소용돌이 입자를 추가합니다.
        long tick = level.getGameTime();
        for (int i = 0; i < 10; i++) {
            double phase = tick * 0.11 + i * (Math.PI * 2.0 / 10.0);
            double x = centerX + Math.sin(phase) * 1.05;
            double y = centerY + Math.cos(phase * 0.72) * 1.55;
            double z = centerZ + Math.sin(phase * 0.5) * 0.18;
            level.sendParticles(ParticleTypes.PORTAL, x, y, z,
                    4, 0.08, 0.10, 0.08, 0.06);
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        MinecraftServer server = event.getServer();
        if (portal != null) removePortal();
        if (activeEvent != null) {
            ServerLevel cave = server.getLevel(CAVE_DIMENSION);
            if (cave != null) clearCaveMobsAndDrops(cave);
            for (Map.Entry<UUID, ReturnPoint> entry : activeEvent.portal.participants.entrySet()) {
                ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
                if (player != null && player.isAlive()) entry.getValue().teleport(player);
                else PENDING_RETURNS.put(entry.getKey(), entry.getValue());
            }
            activeEvent = null;
        }
    }

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        ReturnPoint point = PENDING_RETURNS.remove(player.getUUID());
        if (point == null) point = ReturnPoint.readFromPlayer(player);
        if (point != null) {
            ReturnPoint destination = point;
            MinecraftServer server = player.getServer();
            if (server != null) server.execute(() -> destination.teleport(player));
        }
    }

    private static void finishEvent(MinecraftServer server) {
        EventState state = activeEvent;
        if (state == null) return;
        removePortal();

        ServerLevel cave = server.getLevel(CAVE_DIMENSION);
        if (cave != null) clearCaveMobsAndDrops(cave);

        for (Map.Entry<UUID, ReturnPoint> entry : state.portal.participants.entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player != null && player.isAlive()) {
                entry.getValue().teleport(player);
            } else {
                PENDING_RETURNS.put(entry.getKey(), entry.getValue());
            }
        }
        grantRiskRewards(server, state);
        broadcast(state.portal, "광물 동굴 이벤트가 종료되었습니다.");
        activeEvent = null;
        portal = null;
    }

    private static void grantRiskRewards(MinecraftServer server, EventState state) {
        int bonusDiamonds = 1 + state.variant.difficulty * 2;
        int bonusEmeralds = 2 + state.variant.difficulty * 3;
        for (UUID id : state.portal.participants.keySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) continue;
            player.getInventory().placeItemBackInInventory(new ItemStack(Items.DIAMOND, bonusDiamonds));
            player.getInventory().placeItemBackInInventory(new ItemStack(Items.EMERALD, bonusEmeralds));
            player.displayClientMessage(Component.literal("위험도 보상: 다이아몬드 " + bonusDiamonds + "개, 에메랄드 " + bonusEmeralds + "개"), false);
        }
    }

    private static void removePortal() {
        if (portal == null || portal.closed) return;
        portal.closed = true;
        if (!portal.wasForced) {
            portal.level.setChunkForced(portal.pos.getX() >> 4, portal.pos.getZ() >> 4, false);
        }
        portal = null;
    }

    private static void announce(ServerLevel level, BlockPos pos, String message) {
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(pos.getX(), pos.getY(), pos.getZ()) < 96.0 * 96.0) {
                player.displayClientMessage(Component.literal(message), false);
            }
        }
    }

    private static void broadcast(PortalState state, String message) {
        if (state == null) return;
        MinecraftServer server = state.level.getServer();
        if (server == null) return;
        for (UUID id : state.participants.keySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null) player.displayClientMessage(Component.literal(message), false);
        }
    }

    private static void showTitle(ServerPlayer player, String title, String subtitle) {
        player.connection.send(new ClientboundSetTitlesAnimationPacket(0, 35, 10));
        player.connection.send(new ClientboundSetTitleTextPacket(Component.literal(title)));
        player.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(subtitle)));
    }

    private static void showCenterTitle(ServerPlayer player, String title, String subtitle) {
        player.connection.send(new ClientboundSetTitlesAnimationPacket(0, 20, 0));
        player.connection.send(new ClientboundSetTitleTextPacket(Component.literal(title)));
        player.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(subtitle)));
    }

    private record ReturnPoint(ResourceKey<Level> dimension, double x, double y, double z, float yaw, float pitch) {
        static ReturnPoint capture(ServerPlayer player) {
            ReturnPoint point = new ReturnPoint(player.level().dimension(), player.getX(), player.getY(), player.getZ(),
                    player.getYRot(), player.getXRot());
            CompoundTag tag = player.getPersistentData();
            tag.putBoolean("MineralCaveReturnPending", true);
            tag.putString("MineralCaveReturnDimension", point.dimension.location().toString());
            tag.putDouble("MineralCaveReturnX", point.x);
            tag.putDouble("MineralCaveReturnY", point.y);
            tag.putDouble("MineralCaveReturnZ", point.z);
            tag.putFloat("MineralCaveReturnYaw", point.yaw);
            tag.putFloat("MineralCaveReturnPitch", point.pitch);
            return point;
        }

        static ReturnPoint readFromPlayer(ServerPlayer player) {
            CompoundTag tag = player.getPersistentData();
            if (!tag.getBoolean("MineralCaveReturnPending")) return null;
            ResourceLocation id = ResourceLocation.tryParse(tag.getString("MineralCaveReturnDimension"));
            if (id == null) return null;
            ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, id);
            return new ReturnPoint(dimension, tag.getDouble("MineralCaveReturnX"),
                    tag.getDouble("MineralCaveReturnY"), tag.getDouble("MineralCaveReturnZ"),
                    tag.getFloat("MineralCaveReturnYaw"), tag.getFloat("MineralCaveReturnPitch"));
        }

        void teleport(ServerPlayer player) {
            MinecraftServer server = player.getServer();
            if (server == null) return;
            ServerLevel destination = server.getLevel(dimension);
            if (destination != null) {
                player.teleportTo(destination, x, y, z, yaw, pitch);
                CompoundTag tag = player.getPersistentData();
                tag.remove("MineralCaveReturnPending");
                tag.remove("MineralCaveReturnDimension");
                tag.remove("MineralCaveReturnX");
                tag.remove("MineralCaveReturnY");
                tag.remove("MineralCaveReturnZ");
                tag.remove("MineralCaveReturnYaw");
                tag.remove("MineralCaveReturnPitch");
            }
        }
    }

    private static final class PortalState {
        final ServerLevel level;
        final BlockPos pos;
        final long expiresAt;
        final boolean wasForced;
        final Map<UUID, ReturnPoint> participants = new HashMap<>();
        boolean started;
        boolean closed;
        long joinUntil;
        long countdownEndsAt;

        PortalState(ServerLevel level, BlockPos pos, long expiresAt, boolean wasForced) {
            this.level = level;
            this.pos = pos;
            this.expiresAt = expiresAt;
            this.wasForced = wasForced;
        }
    }

    private enum CaveVariant {
        MOSS("무성한 동굴", "낮음", 0, Blocks.MOSS_BLOCK, Blocks.DEEPSLATE_BRICKS, Blocks.FLOWERING_AZALEA, Blocks.SHROOMLIGHT),
        AMETHYST("자수정 동굴", "낮음", 0, Blocks.CALCITE, Blocks.AMETHYST_BLOCK, Blocks.BUDDING_AMETHYST, Blocks.AMETHYST_CLUSTER),
        DRIPSTONE("종유석 동굴", "중간", 1, Blocks.DRIPSTONE_BLOCK, Blocks.STONE_BRICKS, Blocks.POINTED_DRIPSTONE, Blocks.GLOWSTONE),
        SCULK("심층 동굴", "중간", 1, Blocks.DEEPSLATE, Blocks.POLISHED_DEEPSLATE, Blocks.SCULK, Blocks.SOUL_LANTERN),
        MAGMA("용암 흔적 동굴", "하드", 2, Blocks.BASALT, Blocks.POLISHED_BLACKSTONE_BRICKS, Blocks.MAGMA_BLOCK, Blocks.SHROOMLIGHT);

        final String displayName;
        final String difficultyName;
        final int difficulty;
        final net.minecraft.world.level.block.Block floor, wall, accent, light;
        CaveVariant(String displayName, String difficultyName, int difficulty,
                    net.minecraft.world.level.block.Block floor, net.minecraft.world.level.block.Block wall,
                    net.minecraft.world.level.block.Block accent, net.minecraft.world.level.block.Block light) {
            this.displayName = displayName; this.difficultyName = difficultyName; this.difficulty = difficulty;
            this.floor = floor; this.wall = wall; this.accent = accent; this.light = light;
        }
        static CaveVariant random(Random random) { return values()[random.nextInt(values().length)]; }
    }

    private static final class EventState {
        final PortalState portal;
        final long endsAt;
        final CaveVariant variant;
        final Set<UUID> mobIds = new HashSet<>();
        boolean spawned;
        boolean ending;
        long endingEndsAt;
        int lastCountdownSecond = -1;
        int lastTimerDisplaySecond = -1;

        EventState(PortalState portal, long endsAt, CaveVariant variant) {
            this.portal = portal;
            this.endsAt = endsAt;
            this.variant = variant;
        }
    }
}
