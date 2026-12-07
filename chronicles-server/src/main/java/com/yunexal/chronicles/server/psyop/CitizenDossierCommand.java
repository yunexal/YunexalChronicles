package com.yunexal.chronicles.server.psyop;

import com.yunexal.chronicles.server.YunexalChroniclesPlugin;
import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.demographics.DemographicsAndPermadeathEngine;
import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.geopolitics.KingdomGeopoliticsEngine;
import com.yunexal.chronicles.server.rumors.AgentKnowledgeSoA;
import com.yunexal.chronicles.server.rumors.GlobalRumorInternTable;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.spatial.SpatialHashGrid2D;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Player & Admin Command Suite (Phase 10.4 & Verification):
 *  - /dossier [agentId] : Inspects nearest or specified citizen's dynasty, age, traits, job, and rumors.
 *  - /psyop             : Opens the Tavern PSYOP & Forged Rumor Bribery GUI.
 *  - /chronicles-admin  : Continental seeding (up to 20,000 bots & 200 kingdoms), DB flush, and diagnostics.
 */
public final class CitizenDossierCommand implements CommandExecutor {
    private final YunexalChroniclesPlugin plugin;

    public CitizenDossierCommand(YunexalChroniclesPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String cmd = command.getName().toLowerCase();

        if (cmd.equals("psyop")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("Лише для гравців у грі.");
                return true;
            }
            plugin.getPsyopMenu().openMenu(player);
            return true;
        }

        if (cmd.equals("dossier")) {
            return handleDossier(sender, args);
        }

        if (cmd.equals("chronicles-admin")) {
            if (!sender.hasPermission("yunexal.chronicles.admin")) {
                sender.sendMessage(Component.text("Недостатньо прав.", NamedTextColor.RED));
                return true;
            }
            return handleAdmin(sender, args);
        }
        return false;
    }

    private boolean handleDossier(CommandSender sender, String[] args) {
        AgentSoARegistry soa = plugin.getSoaRegistry();
        int targetId = AgentSoARegistry.NULL_AGENT;

        if (args.length >= 1) {
            try {
                targetId = Integer.parseInt(args[0]);
            } catch (NumberFormatException ignored) {
            }
        } else if (sender instanceof Player p) {
            targetId = plugin.getVisualInspector().findLookedAtOrNearestBotId(
                    ((org.bukkit.craftbukkit.entity.CraftPlayer) p).getHandle(), 24.0);
            if (targetId == AgentSoARegistry.NULL_AGENT) {
                IntArrayList near = new IntArrayList(8);
                plugin.getSpatialGrid().acquireReadSnapshot().queryRadius(
                        (byte) 0, p.getLocation().getX(), p.getLocation().getZ(), 24.0, near);
                double bestDistSq = Double.MAX_VALUE;
                for (int i = 0; i < near.size(); i++) {
                    int id = near.getInt(i);
                    double dx = soa.posX[id] - p.getLocation().getX();
                    double dz = soa.posZ[id] - p.getLocation().getZ();
                    double d2 = dx * dx + dz * dz;
                    if (d2 < bestDistSq) {
                        bestDistSq = d2;
                        targetId = id;
                    }
                }
            }
        }

        if (targetId < 0 || targetId >= AgentSoARegistry.MAX_WORLD_BOTS || soa.aliveFlags[targetId] != AgentSoARegistry.ALIVE_ACTIVE) {
            sender.sendMessage(Component.text("Поблизу не знайдено живого громадянина (або невірний ID).", NamedTextColor.RED));
            return true;
        }

        String fullName = plugin.getNameDictionary().formatFullDisplayName(soa.firstNameId[targetId], soa.dynastyNameId[targetId]);
        int age = plugin.getDemographicsEngine().getAgeDays(soa, targetId, plugin.getCurrentGameDay());
        DemographicsAndPermadeathEngine.LifeStage stage = DemographicsAndPermadeathEngine.LifeStage.forAgeDays(age);
        UrbanEconomyAndProfessionsEngine.ProfessionType[] profVals = UrbanEconomyAndProfessionsEngine.ProfessionType.values();
        UrbanEconomyAndProfessionsEngine.ProfessionType prof = profVals[Math.floorMod(soa.professionId[targetId], profVals.length)];
        KingdomGeopoliticsEngine.KingdomState kingdom = plugin.getGeopoliticsEngine().getKingdom(soa.kingdomId[targetId]);
        BoundedSocialAndPersonalitySoA social = plugin.getSocialSoA();

        sender.sendMessage(Component.text("═══ Досьє Громадянина #" + targetId + ": " + fullName + " ═══", NamedTextColor.GOLD));
        sender.sendMessage(Component.text(" • Держава: " + (kingdom != null ? kingdom.nameUk : "Вільний мандрівник")
                + " | LOD Tier: " + soa.lodTier[targetId], NamedTextColor.YELLOW));
        sender.sendMessage(Component.text(" • Вік: " + age + " дн. (" + stage.name() + ", scale=" + stage.vanillaScale + ")"
                + " | Фах: " + prof.name(), NamedTextColor.GRAY));
        sender.sendMessage(Component.text(String.format(
                " • Риси: Відвага=%.2f, Жадібність=%.2f, Працьовитість=%.2f, Пліткарство=%.2f",
                social.bravery[targetId], social.greed[targetId], social.diligence[targetId], social.gossipiness[targetId]
        ), NamedTextColor.AQUA));

        // Count known rumors
        AgentKnowledgeSoA know = plugin.getKnowledgeSoA();
        GlobalRumorInternTable rTable = plugin.getRumorTable();
        int base = targetId * AgentKnowledgeSoA.SLOTS_PER_AGENT;
        int rumorCount = 0;
        String topRumorDesc = "немає";
        for (int i = 0; i < AgentKnowledgeSoA.SLOTS_PER_AGENT; i++) {
            int rId = know.knownRumorId[base + i];
            if (rId != GlobalRumorInternTable.NULL_RUMOR) {
                rumorCount++;
                if (topRumorDesc.equals("немає")) {
                    topRumorDesc = rTable.getTopic(rId).name() + " (кроків спотворення: " + rTable.hopCount[rId]
                            + ", довіра: " + know.credibility[base + i] + "%)";
                }
            }
        }
        sender.sendMessage(Component.text(" • Відомі чутки (" + rumorCount + "/24): " + topRumorDesc, NamedTextColor.LIGHT_PURPLE));
        var thoughts = plugin.getThoughtRecorder();
        var brain = plugin.getLodOrchestrator().getTier0Brain();
        if (thoughts != null) {
            sender.sendMessage(Component.text(" • Поточна ціль: " + thoughts.getGoalUk(targetId), NamedTextColor.GREEN));
            sender.sendMessage(Component.text(" • Думки 💭: " + thoughts.getThoughtUk(targetId), NamedTextColor.WHITE));
        }
        if (brain != null && brain.getGoalPos(targetId) != null) {
            var gp = brain.getGoalPos(targetId);
            sender.sendMessage(Component.text(" • Маршрут до: (" + gp.getX() + ", " + gp.getY() + ", " + gp.getZ() + ")", NamedTextColor.AQUA));
        }
        return true;
    }

    private boolean handleAdmin(CommandSender sender, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            sender.sendMessage(Component.text(
                    String.format(
                            "Yunexal Chronicles [kingdoms-1] | Живих громадян: %d/%d (Tier0=%d, Tier1=%d, Tier2=%d) | Королівств: %d | Війн: %d | Реліквій: %d | DB Flush: %d мкс",
                            plugin.getSoaRegistry().getActiveCount(),
                            AgentSoARegistry.MAX_WORLD_BOTS,
                            plugin.getTier0Pool().getMaterializedCount(),
                            plugin.getLodOrchestrator().getTier1CountEstimate(),
                            plugin.getLodOrchestrator().getTier2CountEstimate(),
                            plugin.getGeopoliticsEngine().getAllKingdoms().size(),
                            plugin.getGeopoliticsEngine().getActiveWarsCount(),
                            plugin.getRelicManager().getActiveRelicCount(),
                            plugin.getDbFlusher().getLastFlushMicros()
                    ),
                    NamedTextColor.GREEN
            ));
            return true;
        }

        if (args[0].equalsIgnoreCase("seed-continent")) {
            int targetBots = args.length >= 2 ? Math.min(AgentSoARegistry.MAX_WORLD_BOTS, Integer.parseInt(args[1])) : 20_000;
            int targetKingdoms = args.length >= 3 ? Math.min(300, Integer.parseInt(args[2])) : 200;
            long t0 = System.currentTimeMillis();
            int spawned = plugin.seedContinentalCivilization(targetKingdoms, targetBots);
            long elapsed = System.currentTimeMillis() - t0;
            sender.sendMessage(Component.text(
                    "✦ Континент заселено за " + elapsed + " мс! Створено королівств: "
                            + plugin.getGeopoliticsEngine().getAllKingdoms().size()
                            + ", живих громадян у SoA: " + plugin.getSoaRegistry().getActiveCount()
                            + " (додано +" + spawned + ").",
                    NamedTextColor.GOLD
            ));
            return true;
        }

        if (args[0].equalsIgnoreCase("force-flush")) {
            int rows = plugin.getDbFlusher().flushDirtySynchronous(plugin.getSoaRegistry(), plugin.getServerTick(), 20);
            sender.sendMessage(Component.text(
                    "✦ Синхронний UNNEST-скид завершено: записано " + rows + " рядків за "
                            + plugin.getDbFlusher().getLastFlushMicros() + " мкс.",
                    NamedTextColor.AQUA
            ));
            return true;
        }
        return false;
    }
}
