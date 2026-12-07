package com.yunexal.chronicles.server.demographics;

import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Permadeath, Attribute.SCALE Ontogeny, Genetic Crossover, Inheritance, Blood Vendettas,
 * Malthusian Resource Brakes, and Hard 20,000-Bot Logistic Ceiling.
 */
public final class DemographicsAndPermadeathEngine {
    public static final int MAX_KINGDOM_SIZE = 120;
    public static final int MIN_WORLD_BOTS = 300;

    public enum LifeStage {
        CHILD(0.55, 12.0f, 0.115f),       // 0..13 game days
        APPRENTICE(0.85, 18.0f, 0.105f),  // 14..24 game days
        ADULT(1.00, 20.0f, 0.100f),       // 25..69 game days
        ELDER(0.96, 16.0f, 0.088f);       // 70+ game days

        public final double vanillaScale;
        public final float baseMaxHealth;
        public final float baseSpeed;

        LifeStage(double vanillaScale, float baseMaxHealth, float baseSpeed) {
            this.vanillaScale = vanillaScale;
            this.baseMaxHealth = baseMaxHealth;
            this.baseSpeed = baseSpeed;
        }

        public static LifeStage forAgeDays(int ageDays) {
            if (ageDays < 14) return CHILD;
            if (ageDays < 25) return APPRENTICE;
            if (ageDays < 70) return ADULT;
            return ELDER;
        }
    }

    public final int[] parentAAgentId = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    public final int[] parentBAgentId = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    public final int[] spouseAgentId = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    public final int[] mentorAgentId = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    public final short[] mourningUntilDay = new short[AgentSoARegistry.MAX_WORLD_BOTS];
    public final byte[] plagueSeverity = new byte[AgentSoARegistry.MAX_WORLD_BOTS];

    public DemographicsAndPermadeathEngine() {
        Arrays.fill(parentAAgentId, -1);
        Arrays.fill(parentBAgentId, -1);
        Arrays.fill(spouseAgentId, -1);
        Arrays.fill(mentorAgentId, -1);
    }

    public int getAgeDays(AgentSoARegistry soa, int agentId, short currentGameDay) {
        return Math.max(0, currentGameDay - soa.birthGameDay[agentId]);
    }

    public float computeMaxHealthForAge(int ageDays) {
        LifeStage st = LifeStage.forAgeDays(ageDays);
        if (st != LifeStage.ELDER) return st.baseMaxHealth;
        return Math.max(8.0f, 20.0f - 0.45f * (ageDays - 70));
    }

    public double computeNaturalSleepDeathProbability(int ageDays) {
        if (ageDays <= 75) return 0.0;
        return Math.min(0.35, 0.008 * Math.exp(0.11 * (ageDays - 75)));
    }

    /**
     * Logistic ceiling factor 1 - (N / 20000)^2 coupled with Malthusian housing & 10-day food surplus checks.
     */
    public double computeDailyBirthProbability(
            int globalPopulation,
            int settlementPopulation,
            int bedCapacity,
            int breadStock
    ) {
        if (globalPopulation >= AgentSoARegistry.MAX_WORLD_BOTS) return 0.0;
        if (settlementPopulation >= MAX_KINGDOM_SIZE) return 0.0;
        if (settlementPopulation >= bedCapacity) return 0.0; // Housing brake
        int tenDayRations = settlementPopulation * 10;
        if (breadStock < tenDayRations) return 0.0;          // 10-day surplus brake

        double ratio = (double) globalPopulation / (double) AgentSoARegistry.MAX_WORLD_BOTS;
        double logisticFactor = Math.max(0.0, 1.0 - (ratio * ratio));
        return 0.14 * logisticFactor;
    }

    /**
     * Executes irreversible Permadeath: estate inheritance, mourning debuff on friends/kin,
     * blood-feud Vendetta flags against the killer, and slot recycling.
     */
    public int handlePermadeath(
            int deceasedId,
            int killerAgentId,
            UUID killerHumanUuid,
            short currentDay,
            AgentSoARegistry soa,
            BoundedSocialAndPersonalitySoA psych,
            UrbanEconomyAndProfessionsEngine econ
    ) {
        if (soa.aliveFlags[deceasedId] != AgentSoARegistry.ALIVE_ACTIVE) {
            return -1;
        }

        // Determine living heir (spouse -> closest high-affinity kin/friend)
        int heirId = spouseAgentId[deceasedId];
        if (heirId >= 0 && soa.aliveFlags[heirId] != AgentSoARegistry.ALIVE_ACTIVE) {
            heirId = -1;
        }
        long humanKillerHash = killerHumanUuid != null
                ? AgentSoARegistry.mixUuid(killerHumanUuid.getMostSignificantBits(), killerHumanUuid.getLeastSignificantBits())
                : 0L;

        int base = deceasedId << 7;
        for (int s = 0; s < BoundedSocialAndPersonalitySoA.MAX_LINKS_PER_BOT; s++) {
            int friendId = psych.targetAgentId[base + s];
            if (friendId < 0 || soa.aliveFlags[friendId] != AgentSoARegistry.ALIVE_ACTIVE) continue;

            byte aff = psych.affinity[base + s];
            byte flags = psych.relationFlags[base + s];
            if (heirId < 0 && ((flags & BoundedSocialAndPersonalitySoA.FLAG_KIN) != 0 || aff >= 75)) {
                heirId = friendId;
            }
            if (aff >= 65) {
                mourningUntilDay[friendId] = (short) (currentDay + 4);
                if ((aff >= 75 || (flags & BoundedSocialAndPersonalitySoA.FLAG_KIN) != 0) && psych.bravery[friendId] > 0.40f) {
                    if (killerAgentId >= 0 && killerAgentId != friendId) {
                        psych.recordInteraction(friendId, killerAgentId, -90, -80, BoundedSocialAndPersonalitySoA.FLAG_VENDETTA, currentDay);
                    } else if (humanKillerHash != 0L) {
                        psych.addHumanVendetta(friendId, humanKillerHash);
                    }
                }
            }
        }

        // Estate & purse inheritance
        if (heirId >= 0) {
            econ.coinPurse[heirId] += econ.coinPurse[deceasedId];
            if (soa.carriedRelicId[deceasedId] >= 0 && soa.carriedRelicId[heirId] < 0) {
                soa.carriedRelicId[heirId] = soa.carriedRelicId[deceasedId];
            }
        }
        econ.coinPurse[deceasedId] = 0;

        if (spouseAgentId[deceasedId] >= 0 && spouseAgentId[deceasedId] < AgentSoARegistry.MAX_WORLD_BOTS) {
            spouseAgentId[spouseAgentId[deceasedId]] = -1;
        }
        spouseAgentId[deceasedId] = -1;
        parentAAgentId[deceasedId] = -1;
        parentBAgentId[deceasedId] = -1;
        mentorAgentId[deceasedId] = -1;
        plagueSeverity[deceasedId] = 0;
        psych.clearAgentLinks(deceasedId);
        soa.releaseAgent(deceasedId);
        return heirId;
    }

    public int spawnChildCitizen(
            int parentA,
            int parentB,
            short currentDay,
            AgentSoARegistry soa,
            BoundedSocialAndPersonalitySoA psych
    ) {
        UUID uuid = soa.mintBotUuid();
        int childId = soa.allocateAgent(uuid);
        if (childId < 0) return -1;

        ThreadLocalRandom rng = ThreadLocalRandom.current();
        soa.firstNameId[childId] = rng.nextInt(32);
        soa.dynastyNameId[childId] = soa.dynastyNameId[parentA];
        soa.skinVariantId[childId] = (short) rng.nextInt(512);
        soa.dimensionId[childId] = soa.dimensionId[parentA];
        soa.posX[childId] = soa.posX[parentA] + rng.nextDouble(-1.5, 1.5);
        soa.posY[childId] = soa.posY[parentA];
        soa.posZ[childId] = soa.posZ[parentA] + rng.nextDouble(-1.5, 1.5);
        soa.health[childId] = LifeStage.CHILD.baseMaxHealth;
        soa.maxHealth[childId] = LifeStage.CHILD.baseMaxHealth;
        soa.kingdomId[childId] = soa.kingdomId[parentA];
        soa.settlementId[childId] = soa.settlementId[parentA];
        soa.professionId[childId] = (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.UNEMPLOYED_YOUTH.ordinal();
        soa.birthGameDay[childId] = currentDay;

        parentAAgentId[childId] = parentA;
        parentBAgentId[childId] = parentB;
        mentorAgentId[childId] = parentA;

        psych.inheritTraitsWithMutation(childId, parentA, parentB, rng);
        psych.recordInteraction(childId, parentA, 95, 95, BoundedSocialAndPersonalitySoA.FLAG_KIN, currentDay);
        psych.recordInteraction(childId, parentB, 95, 95, BoundedSocialAndPersonalitySoA.FLAG_KIN, currentDay);
        psych.recordInteraction(parentA, childId, 95, 95, BoundedSocialAndPersonalitySoA.FLAG_KIN, currentDay);
        psych.recordInteraction(parentB, childId, 95, 95, BoundedSocialAndPersonalitySoA.FLAG_KIN, currentDay);
        return childId;
    }
}
