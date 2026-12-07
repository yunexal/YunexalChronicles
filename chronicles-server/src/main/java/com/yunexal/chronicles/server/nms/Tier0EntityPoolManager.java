package com.yunexal.chronicles.server.nms;

import com.mojang.authlib.GameProfile;
import com.yunexal.chronicles.server.demographics.DemographicsAndPermadeathEngine;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.soa.InternedNameDictionary;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * Orchestrates materialization, manual doTick() execution, tablist-isolated skin broadcasting
 * (listed = false), and clean dematerialization of up to MAX_LOADED_SERVER_PLAYERS (80) Tier-0 NMS bots.
 *
 * Crucially, bots are NEVER inserted into PlayerList.players, so:
 *  - Bukkit.getOnlinePlayers() and Velocity player counts remain 100% human-only,
 *  - World/playerdata/ and world/stats/ never accumulate 20,000 .dat/.json files,
 *  - ChunkMap entity trackers still broadcast full vanilla player rendering, armor, banners,
 *    Elytra flight, Mace strikes, and Attributes.SCALE to nearby human clients!
 */
public final class Tier0EntityPoolManager {
    public static final int HARD_CAP_TIER0_BOTS = 80;

    private static final EnumSet<ClientboundPlayerInfoUpdatePacket.Action> BOT_INFO_ACTIONS = EnumSet.of(
            ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_HAT
    );

    private final AgentSoARegistry soa;
    private final InternedNameDictionary names;
    private final DemographicsAndPermadeathEngine demographics;
    private final Int2ObjectOpenHashMap<ChronicleBotEntity> activeBots = new Int2ObjectOpenHashMap<>(HARD_CAP_TIER0_BOTS * 2);

    public Tier0EntityPoolManager(
            AgentSoARegistry soa,
            InternedNameDictionary names,
            DemographicsAndPermadeathEngine demographics
    ) {
        this.soa = soa;
        this.names = names;
        this.demographics = demographics;
    }

    public int getMaterializedCount() {
        return activeBots.size();
    }

    public ChronicleBotEntity getBot(int agentId) {
        return activeBots.get(agentId);
    }

    public Int2ObjectOpenHashMap<ChronicleBotEntity> getActiveBotsView() {
        return activeBots;
    }

    public ChronicleBotEntity materializeAgent(
            MinecraftServer server,
            ServerLevel level,
            int agentId,
            short currentGameDay
    ) {
        if (activeBots.containsKey(agentId)) {
            return activeBots.get(agentId);
        }
        if (activeBots.size() >= HARD_CAP_TIER0_BOTS || soa.aliveFlags[agentId] != AgentSoARegistry.ALIVE_ACTIVE) {
            return null;
        }

        UUID uuid = new UUID(soa.uuidMost[agentId], soa.uuidLeast[agentId]);
        String fullName = names.formatFullDisplayName(soa.firstNameId[agentId], soa.dynastyNameId[agentId]);
        String shortTag = names.formatShortTagName(soa.firstNameId[agentId], soa.dynastyNameId[agentId], agentId);
        GameProfile profile = SignedSkinPool.createCitizenProfile(uuid, shortTag, soa.skinVariantId[agentId]);

        ChronicleBotEntity bot = new ChronicleBotEntity(server, level, profile, agentId);
        bot.setCustomName(Component.literal(fullName));
        bot.setCustomNameVisible(true);

        int ageDays = demographics.getAgeDays(soa, agentId, currentGameDay);
        DemographicsAndPermadeathEngine.LifeStage stage = DemographicsAndPermadeathEngine.LifeStage.forAgeDays(ageDays);
        float maxHp = demographics.computeMaxHealthForAge(ageDays);
        bot.syncBiologicalAttributes(stage.vanillaScale, maxHp, stage.baseSpeed);
        bot.setHealth(Math.min(maxHp, Math.max(1.0f, soa.health[agentId])));

        bot.placeInitialMaterializedPosition(
                soa.posX[agentId],
                soa.posY[agentId],
                soa.posZ[agentId],
                soa.yaw[agentId],
                soa.pitch[agentId]
        );
        bot.setDeltaMovement(soa.velX[agentId], soa.velY[agentId], soa.velZ[agentId]);

        // Broadcast listed=false PlayerInfo to online humans BEFORE spawning entity so skins render immediately
        ClientboundPlayerInfoUpdatePacket infoPacket = buildUnlistedBotInfoPacket(bot, fullName);
        for (ServerPlayer human : server.getPlayerList().getPlayers()) {
            if (!(human instanceof ChronicleBotEntity)) {
                human.connection.send(infoPacket);
            }
        }

        level.addNewPlayer(bot);
        soa.lodTier[agentId] = AgentSoARegistry.LOD_TIER_0_NMS;
        activeBots.put(agentId, bot);
        return bot;
    }

    public void sendAllActiveBotProfilesToJoiningHuman(ServerPlayer humanPlayer) {
        if (humanPlayer instanceof ChronicleBotEntity || activeBots.isEmpty()) {
            return;
        }
        List<ClientboundPlayerInfoUpdatePacket.Entry> entries = new ArrayList<>(activeBots.size());
        for (Int2ObjectMap.Entry<ChronicleBotEntity> entry : activeBots.int2ObjectEntrySet()) {
            int id = entry.getIntKey();
            ChronicleBotEntity bot = entry.getValue();
            String fullName = names.formatFullDisplayName(soa.firstNameId[id], soa.dynastyNameId[id]);
            entries.add(new ClientboundPlayerInfoUpdatePacket.Entry(
                    bot.getUUID(),
                    bot.getGameProfile(),
                    false, // listed = false -> NEVER pollutes human TabList!
                    0,
                    GameType.SURVIVAL,
                    Component.literal(fullName),
                    true,
                    0,
                    null
            ));
        }
        humanPlayer.connection.send(new ClientboundPlayerInfoUpdatePacket(BOT_INFO_ACTIONS, entries));
    }

    public void dematerializeAgent(MinecraftServer server, int agentId, byte targetLodTier) {
        ChronicleBotEntity bot = activeBots.remove(agentId);
        if (bot == null) {
            return;
        }
        syncEntityStateBackToSoA(agentId, bot);
        if (soa.aliveFlags[agentId] == AgentSoARegistry.ALIVE_ACTIVE) {
            soa.lodTier[agentId] = targetLodTier;
        }

        ServerLevel level = bot.serverLevel();
        level.removePlayerImmediately(bot, Entity.RemovalReason.DISCARDED);
        bot.getBotConnection().closeCleanly();

        ClientboundPlayerInfoRemovePacket removePacket = new ClientboundPlayerInfoRemovePacket(List.of(bot.getUUID()));
        for (ServerPlayer human : server.getPlayerList().getPlayers()) {
            if (!(human instanceof ChronicleBotEntity)) {
                human.connection.send(removePacket);
            }
        }
    }

    public void dematerializeAll(MinecraftServer server) {
        int[] ids = activeBots.keySet().toIntArray();
        for (int id : ids) {
            dematerializeAgent(server, id, AgentSoARegistry.LOD_TIER_1_REGIONAL);
        }
    }

    public void tickAllMaterializedBots(short currentGameDay) {
        var iterator = activeBots.int2ObjectEntrySet().fastIterator();
        while (iterator.hasNext()) {
            Int2ObjectMap.Entry<ChronicleBotEntity> entry = iterator.next();
            int agentId = entry.getIntKey();
            ChronicleBotEntity bot = entry.getValue();
            if (soa.aliveFlags[agentId] != AgentSoARegistry.ALIVE_ACTIVE || bot.isDeadOrDying()) {
                continue;
            }
            bot.tickSimulatedCitizen();
            syncEntityStateBackToSoA(agentId, bot);
        }
    }

    public void syncEntityStateBackToSoA(int agentId, ChronicleBotEntity bot) {
        soa.posX[agentId] = bot.getX();
        soa.posY[agentId] = bot.getY();
        soa.posZ[agentId] = bot.getZ();
        var dv = bot.getDeltaMovement();
        soa.velX[agentId] = (float) dv.x;
        soa.velY[agentId] = (float) dv.y;
        soa.velZ[agentId] = (float) dv.z;
        soa.yaw[agentId] = bot.getYRot();
        soa.pitch[agentId] = bot.getXRot();
        soa.health[agentId] = bot.getHealth();
        soa.markDirty(agentId);
    }

    private static ClientboundPlayerInfoUpdatePacket buildUnlistedBotInfoPacket(ChronicleBotEntity bot, String fullName) {
        ClientboundPlayerInfoUpdatePacket.Entry entry = new ClientboundPlayerInfoUpdatePacket.Entry(
                bot.getUUID(),
                bot.getGameProfile(),
                false, // listed = false: invisible in TabList, skins still resolve on vanilla client
                0,
                GameType.SURVIVAL,
                Component.literal(fullName),
                true,
                0,
                null
        );
        return new ClientboundPlayerInfoUpdatePacket(BOT_INFO_ACTIONS, entry);
    }
}
