package com.yunexal.chronicles.server.psyop;

import com.yunexal.chronicles.server.YunexalChroniclesPlugin;
import com.yunexal.chronicles.server.building.SettlementArchitectureManager;
import com.yunexal.chronicles.server.cognition.CitizenThoughtRecorder;
import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.geopolitics.KingdomGeopoliticsEngine;
import com.yunexal.chronicles.server.lod.Tier0CitizenAutonomousBrain;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.nms.Tier0EntityPoolManager;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.soa.InternedNameDictionary;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pure Vanilla 1.21.4 Client-Side Visual Inspector Command (`/vision` / `/radar` / `/borders`):
 *  - Shows weighted Voronoi Kingdom & Colony territorial borders in glowing faction-colored dust curtains + compass beacons,
 *  - Draws live citizen Baritone A* navigation trails & target goal markers ("куди ходять"),
 *  - Projects packet-only floating holographic TextDisplay thought bubbles overhead + live crosshair Mind Reader HUD ("читати їхні думки").
 *
 * Zero server-world entities spawned, zero blocks modified, zero lag when disabled!
 */
public final class ChronicleVisualInspector implements CommandExecutor, TabCompleter, Listener {
    private static final int MAX_PATH_BOTS_RENDERED = 16;
    private static final int MAX_THOUGHT_HOLOGRAMS = 14;
    private static final double PATH_RANGE_SQ = 48.0 * 48.0;
    private static final double HOLO_RANGE_SQ = 28.0 * 28.0;

    public static final class ViewerState {
        public boolean showBorders;
        public boolean showPaths;
        public boolean showThoughts;
        public int focusedAgentId = AgentSoARegistry.NULL_AGENT;
        public String lastFocusedThoughtPrinted = "";
        public final Int2ObjectOpenHashMap<Display.TextDisplay> holograms = new Int2ObjectOpenHashMap<>(16);

        public boolean anyActive() {
            return showBorders || showPaths || showThoughts || focusedAgentId != AgentSoARegistry.NULL_AGENT;
        }
    }

    private final YunexalChroniclesPlugin plugin;
    private final Map<UUID, ViewerState> viewers = new HashMap<>();

    public ChronicleVisualInspector(YunexalChroniclesPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player bukkitPlayer)) {
            sender.sendMessage("Команда доступна лише гравцям у світі.");
            return true;
        }
        ViewerState vs = viewers.computeIfAbsent(bukkitPlayer.getUniqueId(), k -> new ViewerState());
        String sub = args.length == 0 ? "all" : args[0].toLowerCase();

        switch (sub) {
            case "off", "clear", "disable" -> {
                vs.showBorders = false;
                vs.showPaths = false;
                vs.showThoughts = false;
                vs.focusedAgentId = AgentSoARegistry.NULL_AGENT;
                clearViewerHolograms(((CraftPlayer) bukkitPlayer).getHandle(), vs);
                bukkitPlayer.sendActionBar(Component.empty());
                bukkitPlayer.sendMessage(Component.text("✦ Візуальний режим вимкнено.", NamedTextColor.GRAY));
            }
            case "borders", "border", "kordon", "кордони" -> {
                vs.showBorders = !vs.showBorders;
                bukkitPlayer.sendMessage(Component.text(
                        "✦ Кордони держав і колоній: " + (vs.showBorders ? "УВІМКНЕНО" : "ВИМКНЕНО"),
                        vs.showBorders ? NamedTextColor.GREEN : NamedTextColor.RED));
            }
            case "paths", "path", "routes", "marshruty", "шляхи" -> {
                vs.showPaths = !vs.showPaths;
                bukkitPlayer.sendMessage(Component.text(
                        "✦ Показ маршрутів і цілей громадян: " + (vs.showPaths ? "УВІМКНЕНО" : "ВИМКНЕНО"),
                        vs.showPaths ? NamedTextColor.GREEN : NamedTextColor.RED));
            }
            case "thoughts", "mind", "dumky", "думки" -> {
                vs.showThoughts = !vs.showThoughts;
                if (!vs.showThoughts) {
                    clearViewerHolograms(((CraftPlayer) bukkitPlayer).getHandle(), vs);
                }
                bukkitPlayer.sendMessage(Component.text(
                        "✦ Читання думок і голограми над громадянами: " + (vs.showThoughts ? "УВІМКНЕНО" : "ВИМКНЕНО"),
                        vs.showThoughts ? NamedTextColor.AQUA : NamedTextColor.RED));
            }
            case "focus" -> {
                if (args.length >= 2 && (args[1].equalsIgnoreCase("clear") || args[1].equalsIgnoreCase("off"))) {
                    vs.focusedAgentId = AgentSoARegistry.NULL_AGENT;
                    vs.lastFocusedThoughtPrinted = "";
                    bukkitPlayer.sendMessage(Component.text("✦ Фокус думок скинуто.", NamedTextColor.GRAY));
                    return true;
                }
                int id = (args.length >= 2) ? parseIntOrDefault(args[1], -1)
                        : findLookedAtOrNearestBotId(((CraftPlayer) bukkitPlayer).getHandle(), 28.0);
                if (id < 0 || id >= AgentSoARegistry.MAX_WORLD_BOTS
                        || plugin.getSoaRegistry().aliveFlags[id] != AgentSoARegistry.ALIVE_ACTIVE) {
                    bukkitPlayer.sendMessage(Component.text("Наведіть приціл на громадянина або вкажіть ID.", NamedTextColor.RED));
                    return true;
                }
                vs.focusedAgentId = id;
                vs.showThoughts = true;
                vs.showPaths = true;
                vs.lastFocusedThoughtPrinted = "";
                String name = plugin.getNameDictionary().formatFullDisplayName(
                        plugin.getSoaRegistry().firstNameId[id], plugin.getSoaRegistry().dynastyNameId[id]);
                bukkitPlayer.sendMessage(Component.text(
                        "✦ Увімкнено стеження за думками та маршрутом: " + name + " (#" + id + ")",
                        NamedTextColor.GOLD));
            }
            case "status", "info" -> {
                ServerPlayer sp = ((CraftPlayer) bukkitPlayer).getHandle();
                KingdomGeopoliticsEngine.KingdomState owner = plugin.getGeopoliticsEngine().findTerritoryOwnerAt(
                        sp.getBlockX(), sp.getBlockZ(), plugin.getEconomyEngine());
                bukkitPlayer.sendMessage(Component.text("═══ Візуальний інспектор (/vision) ═══", NamedTextColor.GOLD));
                bukkitPlayer.sendMessage(Component.text(
                        " • Кордони: " + onOff(vs.showBorders)
                                + " | Маршрути: " + onOff(vs.showPaths)
                                + " | Думки: " + onOff(vs.showThoughts), NamedTextColor.YELLOW));
                if (owner != null) {
                    var ledger = plugin.getEconomyEngine().getLedger(owner.kingdomId);
                    var activePlot = plugin.getArchitectureManager().getOrPlanActivePlot(
                            sp.serverLevel(), owner, ledger);
                    String buildDesc = activePlot != null
                            ? activePlot.type.displayNameUk + " (" + activePlot.nextStepIdx + "/" + activePlot.steps.size() + ")"
                            : "завершено";
                    bukkitPlayer.sendMessage(Component.text(
                            " • Ви зараз у володінні: " + owner.nameUk
                                    + " (населення=" + owner.populationCount
                                    + ", збудовано блоків=" + (ledger != null ? ledger.builtBlocks : 0)
                                    + ", хати=" + (ledger != null ? ledger.shelterHomes.size() : 0) + ")", NamedTextColor.GREEN));
                    bukkitPlayer.sendMessage(Component.text(" • Активне будівництво: " + buildDesc, NamedTextColor.AQUA));
                } else {
                    bukkitPlayer.sendMessage(Component.text(" • Ви зараз на нічийних диких землях.", NamedTextColor.GRAY));
                }
            }
            default -> {
                boolean enable = !(vs.showBorders && vs.showPaths && vs.showThoughts);
                vs.showBorders = enable;
                vs.showPaths = enable;
                vs.showThoughts = enable;
                if (!enable) {
                    vs.focusedAgentId = AgentSoARegistry.NULL_AGENT;
                    clearViewerHolograms(((CraftPlayer) bukkitPlayer).getHandle(), vs);
                    bukkitPlayer.sendActionBar(Component.empty());
                }
                bukkitPlayer.sendMessage(Component.text(
                        enable
                                ? "✦ Візуальний режим УВІМКНЕНО: [Кордони держав ✓] [Маршрути ✓] [Думки над головами ✓]  (/vision off — вимкнути)"
                                : "✦ Усі візуальні індикатори ВИМКНЕНО.",
                        enable ? NamedTextColor.GOLD : NamedTextColor.GRAY));
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("all", "borders", "paths", "thoughts", "focus", "status", "off");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("focus")) {
            return List.of("clear");
        }
        return List.of();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        viewers.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        ViewerState vs = viewers.get(event.getPlayer().getUniqueId());
        if (vs != null) {
            clearViewerHolograms(((CraftPlayer) event.getPlayer()).getHandle(), vs);
        }
    }

    /**
     * Driven cleanly every tick by YunexalChroniclesPlugin; throttles particle & hologram updates (every 4 ticks)
     * and only renders for players who explicitly enabled `/vision`.
     */
    public void tickVisuals(ServerLevel overworld, long serverTick) {
        if (viewers.isEmpty() || serverTick % 4L != 0L) {
            return;
        }
        for (Player bukkitPlayer : Bukkit.getOnlinePlayers()) {
            ViewerState vs = viewers.get(bukkitPlayer.getUniqueId());
            if (vs == null || !vs.anyActive()) continue;
            ServerPlayer sp = ((CraftPlayer) bukkitPlayer).getHandle();
            if (sp.serverLevel() != overworld) continue;

            if (vs.showBorders) {
                renderBordersForViewer(overworld, sp, serverTick);
            }
            if (vs.showPaths) {
                renderPathsForViewer(overworld, sp, vs);
            }
            if (vs.showThoughts) {
                renderThoughtHologramsAndHud(overworld, sp, vs, serverTick);
            }
        }
    }

    private void renderBordersForViewer(ServerLevel level, ServerPlayer viewer, long serverTick) {
        KingdomGeopoliticsEngine geo = plugin.getGeopoliticsEngine();
        UrbanEconomyAndProfessionsEngine eco = plugin.getEconomyEngine();
        double vx = viewer.getX();
        double vz = viewer.getZ();

        for (KingdomGeopoliticsEngine.KingdomState k : geo.getAllKingdoms().values()) {
            double rad = geo.getTerritoryRadiusBlocks(k, eco);
            double distToCenter = Math.hypot(vx - k.capitalX, vz - k.capitalZ);
            if (Math.abs(distToCenter - rad) > 74.0 && distToCenter > rad + 65.0) {
                continue;
            }

            int rgb = k.primaryColor.getTextureDiffuseColor() & 0x00FFFFFF;
            DustParticleOptions primaryDust = new DustParticleOptions(rgb, 1.55f);
            DustParticleOptions accentDust = new DustParticleOptions(k.secondaryColor.getTextureDiffuseColor() & 0x00FFFFFF, 1.9f);

            int steps = Math.max(48, (int) Math.round((2.0 * Math.PI * rad) / 3.2));
            for (int i = 0; i < steps; i++) {
                double angle = (2.0 * Math.PI * i) / steps;
                double bx = k.capitalX + Math.cos(angle) * rad;
                double bz = k.capitalZ + Math.sin(angle) * rad;
                double distSq = (bx - vx) * (bx - vx) + (bz - vz) * (bz - vz);
                if (distSq > 68.0 * 68.0) continue;

                int ibx = (int) Math.floor(bx);
                int ibz = (int) Math.floor(bz);
                if (!level.hasChunk(ibx >> 4, ibz >> 4)) continue;

                // Clip overlapping Voronoi frontiers toward nearest rival center!
                var ownerSlightlyIn = geo.findTerritoryOwnerAt(
                        (int) Math.round(k.capitalX + Math.cos(angle) * (rad - 2.0)),
                        (int) Math.round(k.capitalZ + Math.sin(angle) * (rad - 2.0)),
                        eco);
                if (ownerSlightlyIn != null && ownerSlightlyIn.kingdomId != k.kingdomId) {
                    continue;
                }

                int sy = BoryaTerrain.findSafeDryGroundY(level, ibx, ibz);
                level.sendParticles(viewer, primaryDust, true, false, bx, sy + 0.45, bz, 1, 0.0, 0.0, 0.0, 0.0);
                level.sendParticles(viewer, primaryDust, true, false, bx, sy + 1.85, bz, 1, 0.0, 0.0, 0.0, 0.0);
                if (i % 4 == 0) {
                    level.sendParticles(viewer, accentDust, true, false, bx, sy + 3.4, bz, 1, 0.0, 0.0, 0.0, 0.0);
                }
            }

            // Also highlight active settlement border beacon at Colony Capital Plaza!
            double capDistSq = (k.capitalX - vx) * (k.capitalX - vx) + (k.capitalZ - vz) * (k.capitalZ - vz);
            if (capDistSq <= 68.0 * 68.0 && level.hasChunk(k.capitalX >> 4, k.capitalZ >> 4)) {
                int cy = BoryaTerrain.findSafeDryGroundY(level, k.capitalX, k.capitalZ);
                if ((serverTick / 4L) % 2L == 0L) {
                    level.sendParticles(viewer, accentDust, true, false, k.capitalX + 0.5, cy + 4.5, k.capitalZ + 0.5, 2, 0.1, 1.2, 0.1, 0.0);
                }
            }
        }
    }

    private void renderPathsForViewer(ServerLevel level, ServerPlayer viewer, ViewerState vs) {
        Tier0EntityPoolManager pool = plugin.getTier0Pool();
        Tier0CitizenAutonomousBrain brain = plugin.getLodOrchestrator().getTier0Brain();
        CitizenThoughtRecorder thoughts = plugin.getThoughtRecorder();
        if (brain == null) return;

        List<ChronicleBotEntity> sorted = collectNearestBots(pool, viewer, PATH_RANGE_SQ, MAX_PATH_BOTS_RENDERED);
        for (ChronicleBotEntity bot : sorted) {
            int agentId = bot.getAgentId();
            List<BlockPos> routePts = brain.getRemainingRoutePoints(agentId);
            BlockPos goal = brain.getGoalPos(agentId);
            if (routePts.isEmpty() && goal == null) continue;

            boolean isFocused = (agentId == vs.focusedAgentId);
            DustParticleOptions trailDust = dustForIntent(thoughts.getIntent(agentId), isFocused ? 1.45f : 0.95f);

            int stride = isFocused ? 1 : 2;
            for (int i = 0; i < routePts.size() && i < 36; i += stride) {
                BlockPos pt = routePts.get(i);
                level.sendParticles(viewer, trailDust, true, false,
                        pt.getX() + 0.5, pt.getY() + 0.45, pt.getZ() + 0.5, 1, 0.0, 0.0, 0.0, 0.0);
            }
            if (goal != null) {
                level.sendParticles(viewer, trailDust, true, false,
                        goal.getX() + 0.5, goal.getY() + 1.25, goal.getZ() + 0.5, 2, 0.12, 0.55, 0.12, 0.0);
                if (isFocused) {
                    level.sendParticles(viewer, ParticleTypes.END_ROD, true, false,
                            goal.getX() + 0.5, goal.getY() + 2.2, goal.getZ() + 0.5, 2, 0.05, 0.8, 0.05, 0.01);
                }
            }
        }
    }

    private void renderThoughtHologramsAndHud(ServerLevel level, ServerPlayer viewer, ViewerState vs, long serverTick) {
        Tier0EntityPoolManager pool = plugin.getTier0Pool();
        AgentSoARegistry soa = plugin.getSoaRegistry();
        InternedNameDictionary names = plugin.getNameDictionary();
        CitizenThoughtRecorder thoughts = plugin.getThoughtRecorder();

        List<ChronicleBotEntity> nearby = collectNearestBots(pool, viewer, HOLO_RANGE_SQ, MAX_THOUGHT_HOLOGRAMS);
        Set<Integer> visibleIds = new HashSet<>(nearby.size() * 2);

        for (ChronicleBotEntity bot : nearby) {
            int agentId = bot.getAgentId();
            visibleIds.add(agentId);
            double hx = bot.getX();
            double hy = bot.getY() + bot.getBbHeight() + 0.55;
            double hz = bot.getZ();

            Display.TextDisplay holo = vs.holograms.get(agentId);
            boolean freshSpawn = false;
            if (holo == null) {
                holo = createClientThoughtDisplay(level, hx, hy, hz);
                vs.holograms.put(agentId, holo);
                freshSpawn = true;
            }

            String fullName = names.formatFullDisplayName(soa.firstNameId[agentId], soa.dynastyNameId[agentId]);
            var profVals = UrbanEconomyAndProfessionsEngine.ProfessionType.values();
            var prof = profVals[Math.floorMod(soa.professionId[agentId], profVals.length)];
            String roleUk = localizeRoleUk(prof);
            String goal = thoughts.getGoalUk(agentId);
            String thought = thoughts.getThoughtUk(agentId);
            BlockPos dest = plugin.getLodOrchestrator().getTier0Brain() != null
                    ? plugin.getLodOrchestrator().getTier0Brain().getGoalPos(agentId) : null;
            String destStr = dest != null
                    ? String.format("➜ (%d, %d, %d) [%dm]", dest.getX(), dest.getY(), dest.getZ(),
                    (int) Math.round(Math.sqrt(bot.blockPosition().distSqr(dest))))
                    : "";

            String handName = !bot.getMainHandItem().isEmpty()
                    ? bot.getMainHandItem().getHoverName().getString() : "порожні руки";

            net.minecraft.network.chat.Component nmsText = net.minecraft.network.chat.Component.literal(
                    "§e" + fullName + " §7[" + roleUk + "] §8| §7" + handName + "\n"
                            + "§f💭 " + thought + "\n"
                            + "§b" + goal + (destStr.isEmpty() ? "" : " §7" + destStr));
            holo.setText(nmsText);

            if (freshSpawn) {
                viewer.connection.send(new ClientboundAddEntityPacket(
                        holo.getId(), holo.getUUID(), hx, hy, hz, 0.0f, 0.0f,
                        EntityType.TEXT_DISPLAY, 0, Vec3.ZERO, 0.0));
                viewer.connection.send(new ClientboundSetEntityDataPacket(
                        holo.getId(), holo.getEntityData().packAll()));
            } else {
                viewer.connection.send(new ClientboundTeleportEntityPacket(
                        holo.getId(),
                        new PositionMoveRotation(new Vec3(hx, hy, hz), Vec3.ZERO, 0.0f, 0.0f),
                        Set.of(), false));
                List<SynchedEntityData.DataValue<?>> dirty = holo.getEntityData().packDirty();
                if (dirty != null && !dirty.isEmpty()) {
                    viewer.connection.send(new ClientboundSetEntityDataPacket(holo.getId(), dirty));
                }
            }
        }

        // Remove holograms for bots that walked out of 28m view radius
        var it = vs.holograms.int2ObjectEntrySet().fastIterator();
        List<Integer> toRemoveIds = null;
        while (it.hasNext()) {
            Int2ObjectMap.Entry<Display.TextDisplay> e = it.next();
            if (!visibleIds.contains(e.getIntKey())) {
                if (toRemoveIds == null) toRemoveIds = new ArrayList<>();
                toRemoveIds.add(e.getValue().getId());
                it.remove();
            }
        }
        if (toRemoveIds != null) {
            viewer.connection.send(new ClientboundRemoveEntitiesPacket(toRemoveIds.stream().mapToInt(Integer::intValue).toArray()));
        }

        // ActionBar live Mind Reader + Territory HUD (for focused bot OR citizen under player's crosshairs!)
        int inspectId = (vs.focusedAgentId != AgentSoARegistry.NULL_AGENT)
                ? vs.focusedAgentId
                : findLookedAtOrNearestBotId(viewer, 18.0);
        if (inspectId != AgentSoARegistry.NULL_AGENT && soa.aliveFlags[inspectId] == AgentSoARegistry.ALIVE_ACTIVE) {
            String fullName = names.formatFullDisplayName(soa.firstNameId[inspectId], soa.dynastyNameId[inspectId]);
            String goal = thoughts.getGoalUk(inspectId);
            String thought = thoughts.getThoughtUk(inspectId);
            viewer.sendSystemMessage(
                    net.minecraft.network.chat.Component.literal(
                            "§6" + fullName + " §8| §e" + goal + " §8| §f💭 " + thought),
                    true); // ActionBar!
            if (inspectId == vs.focusedAgentId && !thought.equals(vs.lastFocusedThoughtPrinted)) {
                vs.lastFocusedThoughtPrinted = thought;
                viewer.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§7[Думки §e" + fullName + "§7]: §f" + thought));
            }
        } else if (vs.showBorders) {
            KingdomGeopoliticsEngine.KingdomState owner = plugin.getGeopoliticsEngine().findTerritoryOwnerAt(
                    viewer.getBlockX(), viewer.getBlockZ(), plugin.getEconomyEngine());
            String banner = owner != null
                    ? "§aТериторія: §e" + owner.nameUk + " §7(жителів: " + owner.populationCount + ")"
                    : "§7Нічийні дикі землі";
            viewer.sendSystemMessage(net.minecraft.network.chat.Component.literal(banner), true);
        }
    }

    private static Display.TextDisplay createClientThoughtDisplay(ServerLevel level, double x, double y, double z) {
        Display.TextDisplay d = new Display.TextDisplay(EntityType.TEXT_DISPLAY, level);
        d.setPos(x, y, z);
        d.setBillboardConstraints(Display.BillboardConstraints.CENTER);
        d.setViewRange(0.75f);
        d.setShadowRadius(0.0f);
        d.setFlags((byte) (Display.TextDisplay.FLAG_SHADOW | Display.TextDisplay.FLAG_USE_DEFAULT_BACKGROUND));
        d.getEntityData().set(Display.DATA_POS_ROT_INTERPOLATION_DURATION_ID, 4);
        d.getEntityData().set(Display.TextDisplay.DATA_LINE_WIDTH_ID, 220);
        d.getEntityData().set(Display.TextDisplay.DATA_BACKGROUND_COLOR_ID, 0x9910141A);
        return d;
    }

    private static void clearViewerHolograms(ServerPlayer viewer, ViewerState vs) {
        if (vs.holograms.isEmpty()) return;
        int[] ids = new int[vs.holograms.size()];
        int idx = 0;
        for (Display.TextDisplay d : vs.holograms.values()) {
            ids[idx++] = d.getId();
        }
        vs.holograms.clear();
        viewer.connection.send(new ClientboundRemoveEntitiesPacket(ids));
    }

    private List<ChronicleBotEntity> collectNearestBots(
            Tier0EntityPoolManager pool,
            ServerPlayer viewer,
            double maxDistSq,
            int limit
    ) {
        List<ChronicleBotEntity> list = new ArrayList<>(limit + 8);
        for (ChronicleBotEntity bot : pool.getActiveBotsView().values()) {
            if (!bot.isAlive()) continue;
            if (bot.distanceToSqr(viewer) <= maxDistSq) {
                list.add(bot);
            }
        }
        list.sort(Comparator.comparingDouble(b -> b.distanceToSqr(viewer)));
        if (list.size() > limit) {
            return list.subList(0, limit);
        }
        return list;
    }

    public int findLookedAtOrNearestBotId(ServerPlayer viewer, double maxDist) {
        Vec3 eye = viewer.getEyePosition();
        Vec3 look = viewer.getLookAngle().normalize();
        double maxSq = maxDist * maxDist;

        int lookedId = AgentSoARegistry.NULL_AGENT;
        double bestDot = 0.945;
        int nearestId = AgentSoARegistry.NULL_AGENT;
        double nearestSq = maxSq;

        for (ChronicleBotEntity bot : plugin.getTier0Pool().getActiveBotsView().values()) {
            if (!bot.isAlive()) continue;
            double dSq = bot.distanceToSqr(viewer);
            if (dSq > maxSq) continue;
            if (dSq < nearestSq) {
                nearestSq = dSq;
                nearestId = bot.getAgentId();
            }
            Vec3 toBot = bot.getEyePosition().subtract(eye).normalize();
            double dot = look.dot(toBot);
            if (dot > bestDot) {
                bestDot = dot;
                lookedId = bot.getAgentId();
            }
        }
        return lookedId != AgentSoARegistry.NULL_AGENT ? lookedId : nearestId;
    }

    private static DustParticleOptions dustForIntent(byte intent, float scale) {
        int rgb = switch (intent) {
            case CitizenThoughtRecorder.INTENT_ESCAPE_DIG -> 0xFF6B00; // Orange pit-escape/digging
            case CitizenThoughtRecorder.INTENT_CRAFT_STATION -> 0xFFD000; // Gold crafting/furnace/chest
            case CitizenThoughtRecorder.INTENT_FORESTRY -> 0x2FD65A; // Green forestry
            case CitizenThoughtRecorder.INTENT_MINING -> 0xFF9429; // Amber mining/sand
            case CitizenThoughtRecorder.INTENT_FARMING -> 0x99E64D; // Lime farming
            case CitizenThoughtRecorder.INTENT_BUILDING -> 0x00E5FF; // Cyan house construction
            case CitizenThoughtRecorder.INTENT_COMBAT -> 0xFF2E43; // Red combat
            case CitizenThoughtRecorder.INTENT_SHELTER -> 0xB36BFF; // Purple shelter/home
            default -> 0x7EC8FF; // Sky idle roam
        };
        return new DustParticleOptions(rgb, scale);
    }

    public static String localizeRoleUk(UrbanEconomyAndProfessionsEngine.ProfessionType prof) {
        return switch (prof) {
            case MINER -> "Шахтар";
            case LUMBERJACK -> "Лісоруб";
            case FARMER -> "Фермер";
            case SMELTER -> "Плавильник";
            case BLACKSMITH -> "Коваль";
            case ALCHEMIST_TAVERNKEEPER -> "Алхімік";
            case ARCHITECT -> "Архітектор";
            case BUILDER -> "Будівельник";
            case GUARD -> "Страж";
            case AIRBORNE_GUARD -> "Крилатий страж";
            case GRAVEDIGGER -> "Гробар";
            case COURIER -> "Гонець";
            default -> "Поселенець";
        };
    }

    private static String onOff(boolean v) {
        return v ? "УВІМК" : "ВИМК";
    }

    private static int parseIntOrDefault(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
