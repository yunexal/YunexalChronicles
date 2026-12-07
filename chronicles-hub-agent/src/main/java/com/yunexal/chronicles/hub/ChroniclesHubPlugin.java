package com.yunexal.chronicles.hub;

import com.yunexal.chronicles.protocol.ChronicleChannels;
import com.yunexal.chronicles.protocol.ChronicleWireCodec;
import com.yunexal.chronicles.protocol.NodeHeartbeatPayload;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

public final class ChroniclesHubPlugin extends JavaPlugin implements CommandExecutor {

    private static final TextColor CYAN = TextColor.color(0x00F0FF);
    private static final TextColor GOLD = TextColor.color(0xF0B90B);
    private static final TextColor GREEN = TextColor.color(0x3FB950);

    private final AtomicReference<NodeHeartbeatPayload> latest = new AtomicReference<>();
    private RedisClient redisClient;
    private StatefulRedisPubSubConnection<String, String> pubSub;
    private BukkitTask actionbarTask;
    private String targetNodeId;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.targetNodeId = getConfig().getString("target-node", ChronicleChannels.NODE_ID_DEFAULT);
        getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");
        var cmd = getCommand("chroniclesstatus");
        if (cmd != null) cmd.setExecutor(this);

        String host = System.getenv().getOrDefault("CHRONICLES_REDIS_HOST", getConfig().getString("redis.host", "127.0.0.1"));
        int port = getConfig().getInt("redis.port", 6379);
        String pass = System.getenv().getOrDefault("CHRONICLES_REDIS_PASSWORD", getConfig().getString("redis.password", ""));

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> connectRedis(host, port, pass));
        this.actionbarTask = Bukkit.getScheduler().runTaskTimer(this, this::tickHubOverlay, 60L, 60L);
    }

    @Override
    public void onDisable() {
        if (actionbarTask != null) actionbarTask.cancel();
        try {
            if (pubSub != null) pubSub.close();
            if (redisClient != null) redisClient.shutdown();
        } catch (Exception ignored) {
        }
    }

    private void connectRedis(String host, int port, String pass) {
        try {
            RedisURI.Builder b = RedisURI.builder().withHost(host).withPort(port).withTimeout(Duration.ofSeconds(3));
            if (pass != null && !pass.isBlank()) b.withPassword(pass.toCharArray());
            redisClient = RedisClient.create(b.build());
            pubSub = redisClient.connectPubSub();
            pubSub.addListener(new RedisPubSubAdapter<>() {
                @Override
                public void message(String channel, String message) {
                    if (ChronicleChannels.HEARTBEAT.equals(channel)) {
                        NodeHeartbeatPayload hb = ChronicleWireCodec.fromJson(message, NodeHeartbeatPayload.class);
                        if (hb != null) latest.set(hb);
                    }
                }
            });
            pubSub.async().subscribe(ChronicleChannels.HEARTBEAT);
        } catch (Exception ex) {
            getLogger().warning("ChroniclesHub Redis connect deferred: " + ex.getMessage());
        }
    }

    private void tickHubOverlay() {
        NodeHeartbeatPayload hb = latest.get();
        if (hb == null || System.currentTimeMillis() - hb.epochMillis() > 10_000L) return;
        Component bar = Component.text("⚔ Хроніки: ", GOLD)
                .append(Component.text(hb.humansOnline() + " гравців", GREEN))
                .append(Component.text(" • ", TextColor.color(0x6E7681)))
                .append(Component.text(hb.totalLivingBots() + " живих громадян", CYAN))
                .append(Component.text(" • " + hb.activeKingdoms() + " держав (/chronicles)", GOLD));
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.sendActionBar(bar);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player player && args.length > 0 && "join".equalsIgnoreCase(args[0])) {
            try {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(b);
                out.writeUTF("Connect");
                out.writeUTF(targetNodeId);
                player.sendPluginMessage(this, "BungeeCord", b.toByteArray());
            } catch (Exception ignored) {
            }
            return true;
        }
        NodeHeartbeatPayload hb = latest.get();
        if (hb == null) {
            sender.sendMessage(Component.text("Телеметрія Хронік наразі очікується.", GOLD));
        } else {
            sender.sendMessage(Component.text(String.format(
                    "Хроніки [%s]: %d гравців | %d ботів | %d держав | %.1f TPS",
                    hb.nodeId(), hb.humansOnline(), hb.totalLivingBots(), hb.activeKingdoms(), hb.tps1m()), CYAN));
        }
        return true;
    }
}
