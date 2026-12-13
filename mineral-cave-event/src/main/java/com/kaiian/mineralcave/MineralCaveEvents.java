package com.kaiian.mineralcave;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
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

    // 81x81 playable dungeon, surrounded by an invisible-from-inside bedrock shell.
    private static final int ARENA_MIN = -40;
    private static final int ARENA_MAX = 40;
    private static final int SHELL_MIN = -42;
    private static final int SHELL_MAX = 42;
    private static final int FLOOR_Y = 80;
    private static final int ROOM_MIN_Y = 81;
    private static final int ROOM_MAX_Y = 94;
    private static final int CEILING_Y = 95;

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
                broadcast(state.portal, "자수정 게 23마리가 나타났습니다! 60초 동안 탐험하세요!");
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

        for (int i = 0; i < 23; i++) {
            Entity entity = crabType.create(cave);
            if (!(entity instanceof Mob mob)) continue;

            double angle = (Math.PI * 2.0 * i) / 23.0;
            double radius = 7.0 + (i % 3);
            double x = 0.5 + Math.cos(angle) * radius;
            double z = 0.5 + Math.sin(angle) * radius;
            mob.moveTo(x, FLOOR_Y + 1.0, z, (float) (angle * 180.0 / Math.PI), 0.0F);

            boolean rare = i >= 20;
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

                // Mine and Slash assigns a random mob rarity on spawn. Override it to Common
                // for every event crab, including the three event-labelled "rare" crabs.
                setMineAndSlashCommonRarity(mob);

                AttributeInstance maxHealth = mob.getAttribute(Attributes.MAX_HEALTH);
                if (maxHealth != null) {
                    maxHealth.setBaseValue(health);
                    mob.setHealth((float) health);
                }
                if (rare) {
                    mob.addEffect(new MobEffectInstance(MobEffects.GLOWING, 20 * 60 * 5, 0, false, true));
                }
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
        clearCaveMobsAndDrops(cave);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        // Build a solid, themed dungeon shell first. Bedrock is placed behind the visible
        // cave walls, under the floor and above the ceiling, so players never see it indoors.
        for (int x = SHELL_MIN; x <= SHELL_MAX; x++) {
            for (int z = SHELL_MIN; z <= SHELL_MAX; z++) {
                for (int y = 78; y <= 98; y++) {
                    boolean bedrockShell = Math.abs(x) == SHELL_MAX || Math.abs(z) == SHELL_MAX
                            || y == 78 || y == 79 || y == 97 || y == 98;
                    cursor.set(x, y, z);
                    if (bedrockShell) {
                        cave.setBlockAndUpdate(cursor, Blocks.BEDROCK.defaultBlockState());
                    } else if (y == FLOOR_Y) {
                        cave.setBlockAndUpdate(cursor, variant.floor.defaultBlockState());
                    } else {
                        // The solid interior is carved into open chambers and connecting tunnels below.
                        cave.setBlockAndUpdate(cursor, variant.wall.defaultBlockState());
                    }
                }
            }
        }

        // One large central chamber and four smaller side chambers.
        carveChamber(cave, 0, 0, 16, 16);
        carveChamber(cave, 0, 28, 12, 10);
        carveChamber(cave, 0, -28, 12, 10);
        carveChamber(cave, 28, 0, 10, 12);
        carveChamber(cave, -28, 0, 10, 12);

        // Narrower passages connect each side chamber to the open central chamber.
        carveCorridor(cave, 0, 0, 0, 28, 3);
        carveCorridor(cave, 0, 0, 0, -28, 3);
        carveCorridor(cave, 0, 0, 28, 0, 3);
        carveCorridor(cave, 0, 0, -28, 0, 3);

        // Theme accents and supported lights are placed near chamber edges, not in the spawn area.
        int[][] lightPositions = {
                { -10, -10 }, { 10, -10 }, { -10, 10 }, { 10, 10 },
                { -6, 28 }, { 6, 28 }, { -6, -28 }, { 6, -28 },
                { 28, -6 }, { 28, 6 }, { -28, -6 }, { -28, 6 }
        };
        for (int[] point : lightPositions) {
            cursor.set(point[0], FLOOR_Y + 1, point[1]);
            cave.setBlockAndUpdate(cursor, variant.accent.defaultBlockState());
            cursor.set(point[0], FLOOR_Y + 2, point[1]);
            cave.setBlockAndUpdate(cursor, variant.light.defaultBlockState());
        }

        // The wider arena receives more ore clusters; higher difficulties shift the weights
        // toward diamonds and emeralds while reducing common lapis/gold clusters.
        int veinCount = 4 + RANDOM.nextInt(5) + variant.difficulty * 2;
        for (int i = 0; i < veinCount; i++) {
            BlockPos center = randomWalkableFloorPosition();
            var ore = chooseRareOre(variant.difficulty);
            int pieces = 2 + RANDOM.nextInt(3);
            for (int j = 0; j < pieces; j++) {
                int x = center.getX() + RANDOM.nextInt(3) - 1;
                int z = center.getZ() + RANDOM.nextInt(3) - 1;
                if (!isWalkableArea(x, z)) continue;
                cursor.set(x, FLOOR_Y, z);
                BlockPos orePos = cursor.immutable();
                cave.setBlockAndUpdate(orePos, ore.defaultBlockState());
                MINING_ALLOWED_ORES.add(orePos);
            }
        }

        spawnTreasureChests(cave, variant);
    }

    private static void carveChamber(ServerLevel cave, int centerX, int centerZ, int radiusX, int radiusZ) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = centerX - radiusX; x <= centerX + radiusX; x++) {
            for (int z = centerZ - radiusZ; z <= centerZ + radiusZ; z++) {
                double nx = (double) (x - centerX) / radiusX;
                double nz = (double) (z - centerZ) / radiusZ;
                if (nx * nx + nz * nz > 1.0) continue;
                for (int y = ROOM_MIN_Y; y <= ROOM_MAX_Y; y++) {
                    cursor.set(x, y, z);
                    cave.setBlockAndUpdate(cursor, Blocks.AIR.defaultBlockState());
                }
            }
        }
    }

    private static void carveCorridor(ServerLevel cave, int startX, int startZ, int endX, int endZ, int radius) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int steps = Math.max(Math.abs(endX - startX), Math.abs(endZ - startZ));
        for (int step = 0; step <= steps; step++) {
            double progress = steps == 0 ? 0.0 : (double) step / steps;
            int centerX = (int) Math.round(startX + (endX - startX) * progress);
            int centerZ = (int) Math.round(startZ + (endZ - startZ) * progress);
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dz * dz > radius * radius + 1) continue;
                    int x = centerX + dx;
                    int z = centerZ + dz;
                    if (Math.abs(x) > 38 || Math.abs(z) > 38) continue;
                    for (int y = ROOM_MIN_Y; y <= ROOM_MAX_Y; y++) {
                        cursor.set(x, y, z);
                        cave.setBlockAndUpdate(cursor, Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }
    }

    private static boolean isWalkableArea(int x, int z) {
        if (insideEllipse(x, z, 0, 0, 16, 16)
                || insideEllipse(x, z, 0, 28, 12, 10)
                || insideEllipse(x, z, 0, -28, 12, 10)
                || insideEllipse(x, z, 28, 0, 10, 12)
                || insideEllipse(x, z, -28, 0, 10, 12)) return true;

        return (Math.abs(x) <= 3 && Math.abs(z) <= 28)
                || (Math.abs(z) <= 3 && Math.abs(x) <= 28);
    }

    private static boolean insideEllipse(int x, int z, int centerX, int centerZ, int radiusX, int radiusZ) {
        double nx = (double) (x - centerX) / radiusX;
        double nz = (double) (z - centerZ) / radiusZ;
        return nx * nx + nz * nz <= 1.0;
    }

    private static BlockPos randomWalkableFloorPosition() {
        for (int attempt = 0; attempt < 200; attempt++) {
            int x = RANDOM.nextInt(75) - 37;
            int z = RANDOM.nextInt(75) - 37;
            if (isWalkableArea(x, z) && (x * x + z * z > 100)) {
                return new BlockPos(x, FLOOR_Y, z);
            }
        }
        return new BlockPos(0, FLOOR_Y, 0);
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

    private static void spawnTreasureChests(ServerLevel cave, CaveVariant variant) {
        int chestCount = 2 + variant.difficulty + RANDOM.nextInt(2);
        // Keep every chest in a side chamber, away from the central spawn room.
        // On hard caves, the fifth chest shares a side chamber but uses a different random position.
        int[][] roomCenters = {
                { 0, 28 }, { 0, -28 }, { 28, 0 }, { -28, 0 }
        };
        Set<BlockPos> placed = new HashSet<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int i = 0; i < chestCount; i++) {
            int[] center = roomCenters[i % roomCenters.length];
            boolean created = false;
            for (int attempt = 0; attempt < 30 && !created; attempt++) {
                int x = center[0] + RANDOM.nextInt(9) - 4;
                int z = center[1] + RANDOM.nextInt(9) - 4;
                if (!isWalkableArea(x, z) || (x * x + z * z < 180)) continue;
                pos.set(x, FLOOR_Y + 1, z);
                BlockPos chestPos = pos.immutable();
                if (!placed.add(chestPos)) continue;

                cave.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
                if (cave.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                    chest.setItem(0, new ItemStack(Items.DIAMOND, 1 + RANDOM.nextInt(2 + variant.difficulty)));
                    chest.setItem(1, new ItemStack(Items.EMERALD, 2 + RANDOM.nextInt(3 + variant.difficulty * 2)));
                    chest.setItem(2, new ItemStack(Items.GOLD_INGOT, 4 + RANDOM.nextInt(5 + variant.difficulty * 3)));
                    if (variant.difficulty >= 1) chest.setItem(3, new ItemStack(Items.AMETHYST_SHARD, 4 + RANDOM.nextInt(5)));
                    if (variant.difficulty >= 2) chest.setItem(4, new ItemStack(Items.NETHERITE_SCRAP, 1));
                    chest.setChanged();
                    created = true;
                }
            }
        }
    }

    private static void clearCaveMobsAndDrops(ServerLevel cave) {
        AABB dungeonBounds = new AABB(-48.0, -64.0, -48.0, 48.0, 320.0, 48.0);
        for (Mob mob : cave.getEntitiesOfClass(Mob.class, dungeonBounds)) {
            mob.discard();
        }
        for (ItemEntity item : cave.getEntitiesOfClass(ItemEntity.class, dungeonBounds)) {
            item.discard();
        }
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

        EventState(PortalState portal, long endsAt, CaveVariant variant) {
            this.portal = portal;
            this.endsAt = endsAt;
            this.variant = variant;
        }
    }
}
