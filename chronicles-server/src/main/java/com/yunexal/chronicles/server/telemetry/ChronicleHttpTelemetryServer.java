package com.yunexal.chronicles.server.telemetry;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yunexal.chronicles.server.YunexalChroniclesPlugin;
import com.yunexal.chronicles.server.geopolitics.KingdomGeopoliticsEngine;
import com.yunexal.chronicles.server.rumors.NamedRelicManager;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

/**
 * Read-Only HTTP/JSON Telemetry & Continental Atlas Server on port :8095 (Phase 10.5):
 * Serves zero-lock JSON snapshots on Java 21 Virtual Threads for the Yunexal Portal,
 * live Continental Map, and Grafana/Prometheus monitoring without touching the main tick thread!
 */
public final class ChronicleHttpTelemetryServer {
    private final Logger logger;
    private final YunexalChroniclesPlugin plugin;
    private HttpServer server;

    public ChronicleHttpTelemetryServer(Logger logger, YunexalChroniclesPlugin plugin) {
        this.logger = logger;
        this.plugin = plugin;
    }

    public void start(String bindHost, int port) {
        try {
            server = HttpServer.create(new InetSocketAddress(bindHost, port), 32);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

            server.createContext("/api/v1/continent/summary", this::handleContinentSummary);
            server.createContext("/api/v1/kingdoms", this::handleKingdomsList);
            server.createContext("/api/v1/relics", this::handleRelicsList);

            server.start();
            logger.info("[ChroniclesTelemetry] Read-only HTTP JSON API listening on http://" + bindHost + ":" + port);
        } catch (IOException e) {
            logger.warning("[ChroniclesTelemetry] Failed to bind HTTP port " + port + ": " + e.getMessage());
        }
    }

    private void handleContinentSummary(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, "{\"error\":\"method_not_allowed\"}");
            return;
        }
        String json = String.format(
                java.util.Locale.ROOT,
                "{\"nodeId\":\"kingdoms-1\",\"humanOnline\":%d,\"livingCitizens\":%d,\"maxWorldBots\":20000," +
                        "\"tier0Physical\":%d,\"tier1Regional\":%d,\"tier2Macro\":%d," +
                        "\"activeKingdoms\":%d,\"activeWars\":%d,\"namedRelics\":%d," +
                        "\"tps\":%.2f,\"mspt\":%.2f,\"lastDbFlushMicros\":%d,\"totalDbRowsFlushed\":%d,\"gameDay\":%d}",
                plugin.getHumanOnlineCount(),
                plugin.getSoaRegistry().getActiveCount(),
                plugin.getTier0Pool().getMaterializedCount(),
                plugin.getLodOrchestrator().getTier1CountEstimate(),
                plugin.getLodOrchestrator().getTier2CountEstimate(),
                plugin.getGeopoliticsEngine().getAllKingdoms().size(),
                plugin.getGeopoliticsEngine().getActiveWarsCount(),
                plugin.getRelicManager().getActiveRelicCount(),
                plugin.getRecentTps(),
                plugin.getRollingMspt(),
                plugin.getDbFlusher().getLastFlushMicros(),
                plugin.getDbFlusher().getTotalRowsFlushed(),
                (int) plugin.getCurrentGameDay()
        );
        sendJson(ex, 200, json);
    }

    private void handleKingdomsList(HttpExchange ex) throws IOException {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\"kingdoms\":[");
        boolean first = true;
        for (KingdomGeopoliticsEngine.KingdomState k : plugin.getGeopoliticsEngine().getAllKingdoms().values()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('{')
                    .append("\"id\":").append(k.kingdomId).append(',')
                    .append("\"name\":\"").append(escape(k.nameUk)).append("\",")
                    .append("\"gov\":\"").append(k.governmentType.name()).append("\",")
                    .append("\"doctrine\":\"").append(k.doctrine.name()).append("\",")
                    .append("\"capitalX\":").append(k.capitalX).append(',')
                    .append("\"capitalZ\":").append(k.capitalZ).append(',')
                    .append("\"population\":").append(k.populationCount).append(',')
                    .append("\"treasuryGold\":").append(k.treasuryGold).append(',')
                    .append("\"atWarWith\":").append(k.atWarWithKingdomId)
                    .append('}');
        }
        sb.append("]}");
        sendJson(ex, 200, sb.toString());
    }

    private void handleRelicsList(HttpExchange ex) throws IOException {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"relics\":[");
        boolean first = true;
        for (NamedRelicManager.NamedRelicRecord r : plugin.getRelicManager().getActiveRelics().values()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('{')
                    .append("\"id\":").append(r.relicInternalId()).append(',')
                    .append("\"uuid\":\"").append(r.relicUuid()).append("\",")
                    .append("\"name\":\"").append(escape(r.mythicNameUk())).append("\",")
                    .append("\"kills\":").append(r.totalKills()).append(',')
                    .append("\"maxHit\":").append(r.maxSingleHit()).append(',')
                    .append("\"holderAgentId\":").append(r.currentHolderAgentId())
                    .append('}');
        }
        sb.append("]}");
        sendJson(ex, 200, sb.toString());
    }

    private static void sendJson(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
        }
    }
}
