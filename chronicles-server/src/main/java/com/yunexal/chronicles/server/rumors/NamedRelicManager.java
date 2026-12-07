package com.yunexal.chronicles.server.rumors;

import com.yunexal.chronicles.protocol.MilestoneCategory;
import com.yunexal.chronicles.protocol.WorldMilestoneEvent;
import com.yunexal.chronicles.server.network.ChronicleRedisBus;
import com.yunexal.chronicles.server.persistence.PostgresBatchFlusher;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Emergent Named Relics & Historical Artifacts Engine (Phase 8.6):
 * Ordinary Swords, Maces, Bows, and Elytras ascend into unique Named Relics when:
 *  - Kills >= 15 historical warriors, OR
 *  - Single Mace dive-smash deals >= 80.0 damage, OR
 *  - Elytra survives >= 500,000 blocks (500 km) of continental flight!
 *
 * Relics persist across Permadeath, graves, bandit thefts, and spark RELIC_CRUSADE wars!
 */
public final class NamedRelicManager {
    public static final int KILL_ASCENSION_THRESHOLD = 15;
    public static final float MACE_DAMAGE_ASCENSION_THRESHOLD = 80.0f;
    public static final float ELYTRA_FLIGHT_METERS_THRESHOLD = 500_000.0f;

    public record NamedRelicRecord(
            int relicInternalId,
            UUID relicUuid,
            String mythicNameUk,
            String itemType,
            int totalKills,
            float maxSingleHit,
            int originKingdomId,
            int currentHolderAgentId
    ) {}

    private static final String[] SWORD_TITLES_UK = {
            "Клинок Попелу", "Жнець Династій", "Кривавий Розтин Півночі", "Вирок Королів"
    };
    private static final String[] MACE_TITLES_UK = {
            "Гнів Небесного Купола", "Молот Орбітального Вироку", "Трощитель Бастіонів", "Зіркопад"
    };
    private static final String[] ELYTRA_TITLES_UK = {
            "Крила Тисячі Вітрів", "Першопроходець Стратосфери", "Тінь Сокола"
    };

    private final AtomicInteger relicIdSeq = new AtomicInteger(1);
    private final Int2ObjectOpenHashMap<NamedRelicRecord> activeRelics = new Int2ObjectOpenHashMap<>();
    private final short[] agentWeaponKills = new short[AgentSoARegistry.MAX_WORLD_BOTS];

    public NamedRelicRecord recordKillAndCheckAscension(
            AgentSoARegistry soa,
            int killerAgentId,
            ItemStack weapon,
            String killerName,
            String victimName,
            short currentGameDay,
            GlobalRumorInternTable rumorTable,
            AgentKnowledgeSoA knowledgeSoA,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher
    ) {
        int kills = ++agentWeaponKills[killerAgentId];
        if (soa.carriedRelicId[killerAgentId] != -1) {
            return activeRelics.get(soa.carriedRelicId[killerAgentId]);
        }
        if (kills < KILL_ASCENSION_THRESHOLD) {
            return null;
        }
        String title = SWORD_TITLES_UK[Math.floorMod(killerAgentId, SWORD_TITLES_UK.length)];
        return ascendRelic(
                soa, killerAgentId, weapon, title,
                "Загартований у " + kills + " боях. Останній полеглий: " + victimName,
                kills, 20.0f, currentGameDay, rumorTable, knowledgeSoA, redisBus, dbFlusher
        );
    }

    public NamedRelicRecord checkMaceHitAscension(
            AgentSoARegistry soa,
            int attackerAgentId,
            ItemStack maceStack,
            float singleHitDamage,
            String attackerName,
            short currentGameDay,
            GlobalRumorInternTable rumorTable,
            AgentKnowledgeSoA knowledgeSoA,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher
    ) {
        if (singleHitDamage < MACE_DAMAGE_ASCENSION_THRESHOLD || soa.carriedRelicId[attackerAgentId] != -1) {
            return null;
        }
        String title = MACE_TITLES_UK[Math.floorMod(attackerAgentId, MACE_TITLES_UK.length)];
        return ascendRelic(
                soa, attackerAgentId, maceStack, title,
                "Завдав нищівного удару " + Math.round(singleHitDamage) + " од. з небесного піке (" + attackerName + ")",
                agentWeaponKills[attackerAgentId], singleHitDamage, currentGameDay,
                rumorTable, knowledgeSoA, redisBus, dbFlusher
        );
    }

    public NamedRelicRecord checkElytraDistanceAscension(
            AgentSoARegistry soa,
            int pilotAgentId,
            ItemStack elytraStack,
            float metersFlown,
            String pilotName,
            short currentGameDay,
            GlobalRumorInternTable rumorTable,
            AgentKnowledgeSoA knowledgeSoA,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher
    ) {
        if (metersFlown < ELYTRA_FLIGHT_METERS_THRESHOLD || soa.carriedRelicId[pilotAgentId] != -1) {
            return null;
        }
        String title = ELYTRA_TITLES_UK[Math.floorMod(pilotAgentId, ELYTRA_TITLES_UK.length)];
        return ascendRelic(
                soa, pilotAgentId, elytraStack, title,
                "Подолав понад 500 км небом хронік на плечах " + pilotName,
                0, 0.0f, currentGameDay, rumorTable, knowledgeSoA, redisBus, dbFlusher
        );
    }

    private NamedRelicRecord ascendRelic(
            AgentSoARegistry soa,
            int holderId,
            ItemStack stack,
            String mythicTitle,
            String loreLine,
            int kills,
            float maxHit,
            short currentGameDay,
            GlobalRumorInternTable rumorTable,
            AgentKnowledgeSoA knowledgeSoA,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher
    ) {
        int id = relicIdSeq.getAndIncrement();
        UUID relicUuid = UUID.randomUUID();
        if (stack != null && !stack.isEmpty()) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("§6§l✦ " + mythicTitle + " ✦"));
            stack.set(DataComponents.LORE, new ItemLore(List.of(
                    Component.literal("§7Історична Реліквія Світу"),
                    Component.literal("§e" + loreLine),
                    Component.literal("§8UUID: " + relicUuid.toString().substring(0, 8))
            )));
        }

        NamedRelicRecord rec = new NamedRelicRecord(
                id,
                relicUuid,
                mythicTitle,
                stack != null && !stack.isEmpty() ? stack.getItem().toString() : "minecraft:mace",
                kills,
                maxHit,
                soa.kingdomId[holderId],
                holderId
        );
        activeRelics.put(id, rec);
        soa.carriedRelicId[holderId] = id;
        soa.markDirty(holderId);

        int bx = (int) Math.round(soa.posX[holderId]);
        int bz = (int) Math.round(soa.posZ[holderId]);

        int rumorId = rumorTable.mintObjectiveRumor(
                GlobalRumorInternTable.RumorTopic.NAMED_RELIC_SIGHTING,
                id, holderId, bx, bz, Math.max(100, kills * 10), currentGameDay
        );
        knowledgeSoA.learnRumor(holderId, rumorId, 100, currentGameDay);

        if (redisBus != null) {
            redisBus.publishMilestone(new WorldMilestoneEvent(
                    UUID.randomUUID(),
                    System.currentTimeMillis(),
                    currentGameDay,
                    MilestoneCategory.NAMED_RELIC_ASCENDED,
                    soa.kingdomId[holderId],
                    -1,
                    "НАРОДЖЕННЯ ІСТОРИЧНОЇ РЕЛІКВІЇ",
                    "Зброя «" + mythicTitle + "» увійшла в легенди континенту! (" + loreLine + ")",
                    bx,
                    bz
            ));
        }

        if (dbFlusher != null) {
            persistRelicAsync(dbFlusher, rec, bx, bz, currentGameDay);
        }
        return rec;
    }

    private void persistRelicAsync(PostgresBatchFlusher dbFlusher, NamedRelicRecord rec, int x, int z, short day) {
        Thread.startVirtualThread(() -> {
            String sql = """
                    INSERT INTO named_relics (item_uuid, procedural_title, relic_category, forged_day, total_kills, max_single_hit, last_known_x, last_known_z, last_sighted_day)
                    VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (item_uuid) DO UPDATE SET
                        total_kills = EXCLUDED.total_kills,
                        max_single_hit = EXCLUDED.max_single_hit,
                        last_known_x = EXCLUDED.last_known_x,
                        last_known_z = EXCLUDED.last_known_z,
                        last_sighted_day = EXCLUDED.last_sighted_day
                    """;
            try (Connection c = dbFlusher.getDataSource().getConnection();
                 PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setObject(1, rec.relicUuid());
                ps.setString(2, rec.mythicNameUk());
                ps.setShort(3, day);
                ps.setInt(4, rec.totalKills());
                ps.setFloat(5, rec.maxSingleHit());
                ps.setInt(6, x);
                ps.setInt(7, z);
                ps.setShort(8, day);
                ps.executeUpdate();
            } catch (Exception ignored) {
            }
        });
    }

    public int getActiveRelicCount() {
        return activeRelics.size();
    }

    public Int2ObjectOpenHashMap<NamedRelicRecord> getActiveRelics() {
        return activeRelics;
    }
}
