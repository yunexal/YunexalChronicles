package com.yunexal.chronicles.protocol;

import java.util.UUID;

public record WorldMilestoneEvent(
        UUID eventId,
        long occurredAtEpochMs,
        long worldDay,
        MilestoneCategory category,
        int primaryKingdomId,
        int secondaryKingdomId,
        String headlineUk,
        String detailUk,
        int worldX,
        int worldZ
) {}
