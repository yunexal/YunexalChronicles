package com.yunexal.chronicles.protocol;

public record NodeHeartbeatPayload(
        String nodeId,
        long epochMillis,
        int humansOnline,
        int maxHumans,
        int totalLivingBots,
        int tier0MaterializedBots,
        int tier1RegionalBots,
        int tier2ContinentalBots,
        int activeKingdoms,
        int activeWars,
        double mspt5sAvg,
        double tps1m,
        boolean acceptingTransfers
) {}
