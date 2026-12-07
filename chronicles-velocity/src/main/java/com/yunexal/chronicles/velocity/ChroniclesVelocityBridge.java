package com.yunexal.chronicles.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.yunexal.chronicles.protocol.ChronicleChannels;
import com.yunexal.chronicles.protocol.ChronicleWireCodec;
import com.yunexal.chronicles.protocol.NodeHeartbeatPayload;
import com.yunexal.chronicles.protocol.WorldMilestoneEvent;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

@Plugin(
        id = "yunexalchroniclesvelocity",
        name = "YunexalChroniclesVelocity",
        version = "1.0.0",
        description = "Velocity routing, tab/ping isolation, and Redis milestone bridge for Yunexal Chronicles (kingdoms-1)"
)
public final class ChroniclesVelocityBridge {

    private static final TextColor CYAN = TextColor.color(0x00F0FF);
    private static final TextColor GREEN = TextColor.color(0x3FB950);
    private static final TextColor GOLD = TextColor.color(0xF0B90B);
    private static final TextColor RED = TextColor.color(0xF85149);

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDir;
    private final AtomicReference<NodeHeartbeatPayload> latestHeartbeat = new AtomicReference<>();

    private String targetServerId = ChronicleChannels.NODE_ID_DEFAULT;
    private String hubServerId = ChronicleChannels.HUB_ID_DEFAULT;
    private RedisClient redisClient;
    private StatefulRedisPubSubConnection<String, String> pubSubConn;

    @Inject
    public ChroniclesVelocityBridge(ProxyServer proxy, Logger logger, @DataDirectory Path dataDir) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDir = dataDir;
    }

    @Subscribe
    public void onProxyInit(ProxyInitializeEvent event) {
        Properties props = loadOrCreateConfig();
        this.targetServerId = props.getProperty("chronicles.server-id", ChronicleChannels.NODE_ID_DEFAULT);
        this.hubServerId = props.getProperty("chronicles.hub-id", ChronicleChannels.HUB_ID_DEFAULT);
        String redisHost = System.getenv().getOrDefault("CHRONICLES_REDIS_HOST", props.getProperty("redis.host", "127.0.0.1"));
        int redisPort = Integer.parseInt(props.getProperty("redis.port", "6379"));
        String redisPass = System.getenv().getOrDefault("CHRONICLES_REDIS_PASSWORD", props.getProperty("redis.password", ""));

        CommandMeta meta = proxy.getCommandManager()
                .metaBuilder("chronicles")
                .aliases("kingdoms", "civ")
                .plugin(this)
                .build();
        proxy.getCommandManager().register(meta, new ChroniclesCommand());

        connectRedisAsync(redisHost, redisPort, redisPass);
        logger.info("YunexalChroniclesVelocity ready -> target='{}', redis={}:{}", targetServerId, redisHost, redisPort);
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        try {
            if (pubSubConn != null) pubSubConn.close();
            if (redisClient != null) redisClient.shutdown();
        } catch (Exception ignored) {
        }
    }

    /**
     * Ensures ServerPing reports ONLY genuine human players connected through Velocity,
     * never inflating global network player counts with NMS citizen-bots, while advertising live kingdom telemetry in hover/MOTD if desired.
     */
    @Subscribe
    public void onProxyPing(ProxyPingEvent event) {
        int realHumans = proxy.getPlayerCount();
        ServerPing ping = event.getPing();
        ServerPing.Builder builder = ping.asBuilder();
        int maxPlayers = ping.getPlayers().map(ServerPing.Players::getMax).orElse(200);
        builder.onlinePlayers(realHumans).maximumPlayers(maxPlayers);
        event.setPing(builder.build());
    }

    private void connectRedisAsync(String host, int port, String password) {
        proxy.getScheduler().buildTask(this, () -> {
            try {
                RedisURI.Builder uriBuilder = RedisURI.builder()
                        .withHost(host)
                        .withPort(port)
                        .withTimeout(Duration.ofSeconds(3));
                if (password != null && !password.isBlank()) {
                    uriBuilder.withPassword(password.toCharArray());
                }
                this.redisClient = RedisClient.create(uriBuilder.build());
                this.pubSubConn = redisClient.connectPubSub();
                pubSubConn.addListener(new RedisPubSubAdapter<>() {
                    @Override
                    public void message(String channel, String message) {
                        handleRedisMessage(channel, message);
                    }
                });
                pubSubConn.async().subscribe(
                        ChronicleChannels.HEARTBEAT,
                        ChronicleChannels.MILESTONE,
                        ChronicleChannels.ROUTE_REQ
                );
                logger.info("Subscribed to Yunexal Chronicles Redis Pub/Sub channels.");
            } catch (Exception ex) {
                logger.warn("Chronicles Redis bridge initially unreachable ({}): will operate in direct-routing fallback.", ex.getMessage());
            }
        }).schedule();
    }

    private void handleRedisMessage(String channel, String json) {
        try {
            switch (channel) {
                case ChronicleChannels.HEARTBEAT -> {
                    NodeHeartbeatPayload hb = ChronicleWireCodec.fromJson(json, NodeHeartbeatPayload.class);
                    if (hb != null && targetServerId.equalsIgnoreCase(hb.nodeId())) {
                        latestHeartbeat.set(hb);
                    }
                }
                case ChronicleChannels.MILESTONE -> {
                    WorldMilestoneEvent ev = ChronicleWireCodec.fromJson(json, WorldMilestoneEvent.class);
                    if (ev != null) {
                        broadcastMilestoneToHub(ev);
                    }
                }
                case ChronicleChannels.ROUTE_REQ -> {
                    // Format: "<uuid>:<serverName>" used during GracefulShutdown evacuation to hub1
                    int sep = json.indexOf(':');
                    if (sep > 0) {
                        UUID playerId = UUID.fromString(json.substring(0, sep).trim());
                        String destName = json.substring(sep + 1).trim();
                        proxy.getPlayer(playerId).ifPresent(p ->
                                proxy.getServer(destName).ifPresent(srv -> p.createConnectionRequest(srv).fireAndForget()));
                    }
                }
            }
        } catch (Exception ex) {
            logger.debug("Malformed Chronicles Redis frame on {}: {}", channel, ex.getMessage());
        }
    }

    private void broadcastMilestoneToHub(WorldMilestoneEvent ev) {
        Optional<RegisteredServer> hubOpt = proxy.getServer(hubServerId);
        if (hubOpt.isEmpty()) return;
        Component msg = Component.text("⚔ [Хроніки Юнексалу] ", GOLD, TextDecoration.BOLD)
                .append(Component.text(ev.headlineUk(), CYAN).decoration(TextDecoration.BOLD, false))
                .hoverEvent(HoverEvent.showText(
                        Component.text(ev.detailUk() + "\nДень світу: " + ev.worldDay() + " | Натисніть /chronicles", NamedTextColor.GRAY)
                ));
        for (Player p : hubOpt.get().getPlayersConnected()) {
            p.sendMessage(msg);
        }
    }

    private Properties loadOrCreateConfig() {
        Properties props = new Properties();
        try {
            Files.createDirectories(dataDir);
            Path cfg = dataDir.resolve("chronicles-velocity.properties");
            if (Files.exists(cfg)) {
                try (var in = Files.newInputStream(cfg)) {
                    props.load(in);
                }
            } else {
                props.setProperty("chronicles.server-id", ChronicleChannels.NODE_ID_DEFAULT);
                props.setProperty("chronicles.hub-id", ChronicleChannels.HUB_ID_DEFAULT);
                props.setProperty("redis.host", "127.0.0.1");
                props.setProperty("redis.port", "6379");
                props.setProperty("redis.password", "CHANGE_ME_REDIS_PASSWORD");
                try (var out = Files.newOutputStream(cfg)) {
                    props.store(out, "Yunexal Chronicles Velocity Bridge Configuration");
                }
            }
        } catch (IOException ex) {
            logger.warn("Could not write chronicles-velocity.properties: {}", ex.getMessage());
        }
        return props;
    }

    private final class ChroniclesCommand implements SimpleCommand {
        @Override
        public void execute(Invocation invocation) {
            NodeHeartbeatPayload hb = latestHeartbeat.get();
            if (invocation.arguments().length > 0 && "status".equalsIgnoreCase(invocation.arguments()[0])) {
                if (hb == null || System.currentTimeMillis() - hb.epochMillis() > 10_000L) {
                    invocation.source().sendMessage(Component.text("Вузол Хронік (" + targetServerId + "): телеметрія офлайн або запускається.", RED));
                } else {
                    invocation.source().sendMessage(Component.text("═══ Хроніки Юнексалу (" + hb.nodeId() + ") ═══", GOLD));
                    invocation.source().sendMessage(Component.text(String.format(
                            "Гравців: %d/%d | Живих громадян-ботів: %d (T0:%d T1:%d T2:%d)",
                            hb.humansOnline(), hb.maxHumans(), hb.totalLivingBots(),
                            hb.tier0MaterializedBots(), hb.tier1RegionalBots(), hb.tier2ContinentalBots()), CYAN));
                    invocation.source().sendMessage(Component.text(String.format(
                            "Держав: %d | Воєн: %d | TPS: %.2f | MSPT: %.2f ms",
                            hb.activeKingdoms(), hb.activeWars(), hb.tps1m(), hb.mspt5sAvg()), GREEN));
                }
                return;
            }

            if (!(invocation.source() instanceof Player player)) {
                invocation.source().sendMessage(Component.text("Використовуйте /chronicles status з консолі.", RED));
                return;
            }

            boolean alreadyThere = player.getCurrentServer()
                    .map(s -> s.getServerInfo().getName().equalsIgnoreCase(targetServerId))
                    .orElse(false);
            if (alreadyThere) {
                player.sendMessage(Component.text("Ви вже перебуваєте у світі Хронік!", CYAN));
                return;
            }

            if (hb != null && System.currentTimeMillis() - hb.epochMillis() < 8_000L) {
                if (!hb.acceptingTransfers()) {
                    player.sendMessage(Component.text("Світ Хронік наразі зберігає стан або перевантажений (MSPT > 44ms). Спробуйте за мить!", RED));
                    return;
                }
            }

            Optional<RegisteredServer> target = proxy.getServer(targetServerId);
            if (target.isEmpty()) {
                player.sendMessage(Component.text("Сервер " + targetServerId + " не зареєстровано у Velocity.", RED));
                return;
            }

            int bots = hb != null ? hb.totalLivingBots() : 0;
            int states = hb != null ? hb.activeKingdoms() : 0;
            player.sendMessage(Component.text("Перехід у Хроніки Юнексалу ", GREEN)
                    .append(Component.text("(" + bots + " живих громадян, " + states + " держав)...", GOLD)));
            player.createConnectionRequest(target.get()).fireAndForget();
        }
    }
}
