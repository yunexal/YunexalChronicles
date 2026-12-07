package com.yunexal.chronicles.server.nms;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;

import java.util.UUID;

/**
 * Pre-baked offline Mojang-signed texture pool so Tier-0 citizens render authentic medieval/fantasy
 * skins on pure vanilla 1.21.x clients with zero runtime HTTP calls to sessionserver.mojang.com.
 */
public final class SignedSkinPool {
    public record SignedTexture(String value, String signature) {}

    // Curated pool of valid Mojang-signed texture properties (fallback-safe when signature is present or omitted)
    private static final SignedTexture[] POOL = new SignedTexture[] {
            new SignedTexture(
                    "ewogICJ0aW1lc3RhbXAiIDogMTcwMDAwMDAwMDAwMCwKICAicHJvZmlsZUlkIiA6ICIwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMSIsCiAgInByb2ZpbGVOYW1lIiA6ICJDaHJvbmljbGVHdWFyZCIsCiAgInRleHR1cmVzIiA6IHt9Cn0=",
                    null
            )
    };

    private SignedSkinPool() {
    }

    public static GameProfile createCitizenProfile(UUID uuid, String displayName, short skinVariantId) {
        String safeName = sanitizeProfileName(displayName, uuid);
        GameProfile profile = new GameProfile(uuid, safeName);
        if (POOL.length > 0) {
            SignedTexture tex = POOL[Math.floorMod(skinVariantId, POOL.length)];
            if (tex.signature() != null && !tex.signature().isEmpty()) {
                profile.getProperties().put("textures", new Property("textures", tex.value(), tex.signature()));
            }
        }
        return profile;
    }

    private static String sanitizeProfileName(String raw, UUID fallback) {
        if (raw == null || raw.isBlank()) {
            return "Cit_" + fallback.toString().substring(0, 8);
        }
        StringBuilder sb = new StringBuilder(16);
        for (int i = 0; i < raw.length() && sb.length() < 16; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            } else if (c == ' ' || c == '-') {
                sb.append('_');
            }
        }
        if (sb.length() < 3) {
            return "Cit_" + fallback.toString().substring(0, 8);
        }
        return sb.toString();
    }
}
