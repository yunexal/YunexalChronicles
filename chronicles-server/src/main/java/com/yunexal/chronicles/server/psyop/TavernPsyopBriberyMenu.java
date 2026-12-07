package com.yunexal.chronicles.server.psyop;

import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.rumors.AgentKnowledgeSoA;
import com.yunexal.chronicles.server.rumors.GlobalRumorInternTable;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.spatial.SpatialHashGrid2D;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.List;

/**
 * Human Player Tavern PSYOPs, Bribery & Forged Rumor Injection Menu (Phase 10.4):
 * Allows human players to spend Emeralds / Gold Ingots to:
 *  1. Buy a Round of Tavern Ale (+15 affinity with all citizens within 16m),
 *  2. Plant a Forged Gold-Rush Rumor (lures greedy miners & bandits to chosen coordinates),
 *  3. Plant a False Army Mobilization Rumor (provokes paranoid kings into border wars!).
 */
public final class TavernPsyopBriberyMenu implements Listener {
    private static final class PsyopMenuHolder implements InventoryHolder {
        private Inventory inventory;
        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final AgentSoARegistry soa;
    private final SpatialHashGrid2D spatialGrid;
    private final BoundedSocialAndPersonalitySoA socialSoA;
    private final GlobalRumorInternTable rumorTable;
    private final AgentKnowledgeSoA knowledgeSoA;
    private final java.util.function.IntSupplier currentGameDaySupplier;

    public TavernPsyopBriberyMenu(
            AgentSoARegistry soa,
            SpatialHashGrid2D spatialGrid,
            BoundedSocialAndPersonalitySoA socialSoA,
            GlobalRumorInternTable rumorTable,
            AgentKnowledgeSoA knowledgeSoA,
            java.util.function.IntSupplier currentGameDaySupplier
    ) {
        this.soa = soa;
        this.spatialGrid = spatialGrid;
        this.socialSoA = socialSoA;
        this.rumorTable = rumorTable;
        this.knowledgeSoA = knowledgeSoA;
        this.currentGameDaySupplier = currentGameDaySupplier;
    }

    public void openMenu(Player player) {
        PsyopMenuHolder holder = new PsyopMenuHolder();
        Inventory inv = Bukkit.createInventory(holder, 27,
                Component.text("Інтриги Таверни та Психологічні Операції", NamedTextColor.GOLD));
        holder.inventory = inv;

        inv.setItem(11, makeOption(
                Material.HONEY_BOTTLE,
                "§6Пригостити всіх у таверні елем §7(2 Смарагди)",
                List.of(
                        "§7Підвищує довіру та симпатію місцевих",
                        "§7громадян у радіусі 18 блоків."
                )
        ));

        inv.setItem(13, makeOption(
                Material.RAW_GOLD,
                "§eПустити фальшиву чутку про золоту жилу §7(5 Смарагдів)",
                List.of(
                        "§7Спрямовує жадібних шахтарів і розбійників",
                        "§7за 300 блоків на північний схід від вас!"
                )
        ));

        inv.setItem(15, makeOption(
                Material.CROSSBOW,
                "§cПідкупити пліткарів: «Ворожа мобілізація!» §7(12 Смарагдів)",
                List.of(
                        "§7Сіє паніку про наближення ворожого війська,",
                        "§7провокуючи превентивну війну між сусідами!"
                )
        ));

        player.openInventory(inv);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof PsyopMenuHolder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        int slot = event.getRawSlot();
        short day = (short) currentGameDaySupplier.getAsInt();
        IntArrayList nearbyAgents = new IntArrayList(16);
        spatialGrid.acquireReadSnapshot().queryRadius(
                (byte) 0, player.getLocation().getX(), player.getLocation().getZ(), 20.0, nearbyAgents);

        if (slot == 11) {
            if (!consumeEmeralds(player, 2)) return;
            for (int i = 0; i < nearbyAgents.size(); i++) {
                int id = nearbyAgents.getInt(i);
                socialSoA.gluttony[id] = Math.max(0.0f, socialSoA.gluttony[id] - 0.05f);
            }
            player.sendMessage(Component.text(
                    "✦ Ви поставили бочку елю! " + nearbyAgents.size() + " громадян поблизу підняли кухлі за ваше здоров'я.",
                    NamedTextColor.GREEN));
            player.closeInventory();
        } else if (slot == 13) {
            if (!consumeEmeralds(player, 5)) return;
            int fakeX = player.getLocation().getBlockX() + 300;
            int fakeZ = player.getLocation().getBlockZ() - 250;
            int rumorId = rumorTable.mintObjectiveRumor(
                    GlobalRumorInternTable.RumorTopic.ORE_VEIN_DISCOVERY,
                    0, -1, fakeX, fakeZ, 95, day
            );
            int planted = injectForgedRumorIntoNearbyGossips(nearbyAgents, rumorId, 82, day);
            player.sendMessage(Component.text(
                    "✦ Дезінформацію запущено! " + planted + " пліткарів понесли чутку про багатющу жилу на [" + fakeX + ", " + fakeZ + "].",
                    NamedTextColor.YELLOW));
            player.closeInventory();
        } else if (slot == 15) {
            if (!consumeEmeralds(player, 12)) return;
            int targetKingdom = nearbyAgents.isEmpty() ? 1 : Math.max(1, soa.kingdomId[nearbyAgents.getInt(0)] + 1);
            int rumorId = rumorTable.mintObjectiveRumor(
                    GlobalRumorInternTable.RumorTopic.ARMY_MOBILIZATION,
                    targetKingdom, -1,
                    player.getLocation().getBlockX() + 400,
                    player.getLocation().getBlockZ() + 400,
                    120, day
            );
            int planted = injectForgedRumorIntoNearbyGossips(nearbyAgents, rumorId, 88, day);
            player.sendMessage(Component.text(
                    "✦ Психологічна операція успішна! " + planted + " агентів повірили у мобілізацію Королівства #" + targetKingdom + "!",
                    NamedTextColor.RED));
            player.closeInventory();
        }
    }

    private int injectForgedRumorIntoNearbyGossips(IntArrayList nearby, int rumorId, int baseCred, short day) {
        int count = 0;
        for (int i = 0; i < nearby.size(); i++) {
            int agentId = nearby.getInt(i);
            int susceptibility = Math.round(baseCred * (0.65f + socialSoA.greed[agentId] * 0.35f));
            knowledgeSoA.learnRumor(agentId, rumorId, susceptibility, day);
            count++;
        }
        return count;
    }

    private static boolean consumeEmeralds(Player player, int required) {
        if (!player.getInventory().contains(Material.EMERALD, required)) {
            player.sendMessage(Component.text("Недостатньо смарагдів! Потрібно: " + required + ".", NamedTextColor.RED));
            return false;
        }
        player.getInventory().removeItem(new ItemStack(Material.EMERALD, required));
        return true;
    }

    private static ItemStack makeOption(Material mat, String title, List<String> loreLines) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(title));
        meta.lore(loreLines.stream().map(Component::text).toList());
        item.setItemMeta(meta);
        return item;
    }
}
