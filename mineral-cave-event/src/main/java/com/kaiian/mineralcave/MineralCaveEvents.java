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

    private static PortalState portal;
    private static EventState activeEvent;
    private static final Map<UUID, ReturnPoint> PENDING_RETURNS = new HashMap<>();
    private static final Random RANDOM = new Random();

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
                activeEvent = new EventState(portal, portal.countdownEndsAt + EVENT_DURATION_TICKS);
                prepareCave(cave);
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
                broadcast(state.portal, "자수정 게 23마리가 나타났습니다! 60초 동안 처치하세요!");
            } else if (ticksLeft % 20 == 0) {
                String number = String.valueOf(Math.max(1, ticksLeft / 20));
                for (UUID id : state.portal.participants.keySet()) {
                    ServerPlayer player = server.getPlayerList().getPlayer(id);
                    if (player != null) showTitle(player, number, "준비하세요!");
                }
            }
            return;
        }

        long remaining = state.endsAt - now;
        if (remaining <= 0) {
            finishEvent(server);
            return;
        }

        int seconds = (int) Math.ceil(remaining / 20.0);
        for (UUID id : state.portal.participants.keySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null || player.level().dimension() != CAVE_DIMENSION) continue;
            player.displayClientMessage(Component.literal("광물 동굴 종료까지: " + seconds + "초"), true);
            if (seconds == 5 && remaining % 20 == 0) {
                showTitle(player, "5초 남았습니다!", "곧 원래 위치로 돌아갑니다.");
                player.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 1.0F, 1.0F);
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
            mob.moveTo(x, 81.0, z, (float) (angle * 180.0 / Math.PI), 0.0F);

            boolean rare = i >= 20;
            double health = rare ? 200.0 : 50.0;
            AttributeInstance maxHealth = mob.getAttribute(Attributes.MAX_HEALTH);
            if (maxHealth != null) {
                maxHealth.setBaseValue(health);
                mob.setHealth((float) health);
            }
            mob.getPersistentData().putBoolean("MineralCaveEventMob", true);
            mob.getPersistentData().putBoolean("MineralCaveRareMob", rare);
            mob.setPersistenceRequired();
            if (rare) {
                mob.setCustomName(Component.literal("희귀 자수정 게"));
                mob.setCustomNameVisible(true);
                // 희귀 자수정 게는 던전 안에서 쉽게 찾을 수 있도록 발광 효과를 유지합니다.
                mob.addEffect(new MobEffectInstance(MobEffects.GLOWING, 20 * 60 * 5, 0, false, true));
            }
            if (cave.addFreshEntity(mob)) state.mobIds.add(mob.getUUID());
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

    private static void prepareCave(ServerLevel cave) {
        // 이전 이벤트의 몬스터와 바닥 아이템을 먼저 정리합니다.
        clearCaveMobsAndDrops(cave);

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = -24; x <= 24; x++) {
            for (int z = -24; z <= 24; z++) {
                boolean boundary = Math.abs(x) == 24 || Math.abs(z) == 24;
                cursor.set(x, 80, z);
                if (boundary) {
                    cave.setBlockAndUpdate(cursor, Blocks.DEEPSLATE_TILES.defaultBlockState());
                } else {
                    int floorVariant = RANDOM.nextInt(100);
                    var floor = floorVariant < 62 ? Blocks.MOSS_BLOCK
                            : floorVariant < 82 ? Blocks.ROOTED_DIRT
                            : floorVariant < 93 ? Blocks.CLAY : Blocks.STONE;
                    cave.setBlockAndUpdate(cursor, floor.defaultBlockState());
                }

                for (int y = 81; y <= 94; y++) {
                    cursor.set(x, y, z);
                    boolean wall = boundary && y < 94;
                    boolean roof = y == 94;
                    if (wall || roof) {
                        var wallBlock = (RANDOM.nextInt(100) < 18 && wall)
                                ? Blocks.MOSS_BLOCK : Blocks.DEEPSLATE_BRICKS;
                        cave.setBlockAndUpdate(cursor, wall || roof
                                ? (roof ? Blocks.DEEPSLATE_BRICKS.defaultBlockState() : wallBlock.defaultBlockState())
                                : Blocks.AIR.defaultBlockState());
                    } else {
                        cave.setBlockAndUpdate(cursor, Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }

        // 무성한 동굴 느낌의 이끼 바닥, 작은 아자alea 군락, 천장의 포자 꽃을 배치합니다.
        // 물/물에 잠기는 블록은 배치하지 않습니다.
        for (int x = -21; x <= 21; x += 3) {
            for (int z = -21; z <= 21; z += 3) {
                if (RANDOM.nextInt(100) < 72) {
                    cursor.set(x, 81, z);
                    cave.setBlockAndUpdate(cursor, Blocks.MOSS_CARPET.defaultBlockState());
                }
                if (RANDOM.nextInt(100) < 13) {
                    cursor.set(x, 81, z);
                    cave.setBlockAndUpdate(cursor, (RANDOM.nextBoolean()
                            ? Blocks.AZALEA : Blocks.FLOWERING_AZALEA).defaultBlockState());
                }
                if (RANDOM.nextInt(100) < 10) {
                    cursor.set(x, 93, z);
                    cave.setBlockAndUpdate(cursor, Blocks.SPORE_BLOSSOM.defaultBlockState());
                }
                if (RANDOM.nextInt(100) < 14) {
                    cursor.set(x, 92, z);
                    cave.setBlockAndUpdate(cursor, Blocks.HANGING_ROOTS.defaultBlockState());
                }
            }
        }

        // 가장자리에 이끼와 뿌리를 더해 인공적인 네모 상자 느낌을 줄입니다.
        for (int i = -20; i <= 20; i += 4) {
            cursor.set(-23, 82, i);
            cave.setBlockAndUpdate(cursor, Blocks.MOSS_BLOCK.defaultBlockState());
            cursor.set(23, 82, i);
            cave.setBlockAndUpdate(cursor, Blocks.MOSS_BLOCK.defaultBlockState());
            cursor.set(i, 82, -23);
            cave.setBlockAndUpdate(cursor, Blocks.MOSS_BLOCK.defaultBlockState());
            cursor.set(i, 82, 23);
            cave.setBlockAndUpdate(cursor, Blocks.MOSS_BLOCK.defaultBlockState());
        }

        // 은은한 조명은 기존처럼 천장 가까이에 유지합니다.
        for (int x = -20; x <= 20; x += 10) {
            for (int z = -20; z <= 20; z += 10) {
                cursor.set(x, 92, z);
                cave.setBlockAndUpdate(cursor, Blocks.SHROOMLIGHT.defaultBlockState());
            }
        }
    }

    private static void clearCaveMobsAndDrops(ServerLevel cave) {
        AABB dungeonBounds = new AABB(-32.0, -64.0, -32.0, 32.0, 320.0, 32.0);
        for (Mob mob : cave.getEntitiesOfClass(Mob.class, dungeonBounds)) {
            mob.discard();
        }
        for (ItemEntity item : cave.getEntitiesOfClass(ItemEntity.class, dungeonBounds)) {
            item.discard();
        }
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
        broadcast(state.portal, "광물 동굴 이벤트가 종료되었습니다.");
        activeEvent = null;
        portal = null;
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

    private static final class EventState {
        final PortalState portal;
        final long endsAt;
        final Set<UUID> mobIds = new HashSet<>();
        boolean spawned;

        EventState(PortalState portal, long endsAt) {
            this.portal = portal;
            this.endsAt = endsAt;
        }
    }
}
