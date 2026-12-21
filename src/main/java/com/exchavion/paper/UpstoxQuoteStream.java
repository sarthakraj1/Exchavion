package com.exchavion.paper;

import com.google.gson.Gson;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Shares one Upstox WebSocket among the local dashboard's recent selections. */
final class UpstoxQuoteStream {
    record Quote(Double price, Double previousClose, Long lastTradeTime, String status, boolean connected, String message) {}
    record Tick(double price, double previousClose, long time) {}

    @FunctionalInterface
    interface Authorization {
        URI get() throws IOException, InterruptedException;
    }

    private static final Gson JSON = new Gson();
    private static final int MAX_SYMBOLS = 32;
    private static final int MAX_MESSAGE_BYTES = 512 * 1024;
    private static final long RETRY_DELAY = Duration.ofSeconds(10).toNanos();
    private static final long STREAM_TIMEOUT = Duration.ofSeconds(90).toNanos();

    private final HttpClient http;
    private final Authorization authorization;
    private final LinkedHashSet<String> subscribed = new LinkedHashSet<>();
    private final Map<String, Tick> ticks = new HashMap<>();
    private final Map<String, MarketDataFeedV3.MarketStatus> statuses = new HashMap<>();
    private WebSocket socket;
    private CompletionStage<?> sends = CompletableFuture.completedFuture(null);
    private boolean connecting;
    private long retryAt = System.nanoTime();
    private long lastFrame;
    private String message = "";

    UpstoxQuoteStream(HttpClient http, Authorization authorization) {
        this.http = http;
        this.authorization = authorization;
    }

    synchronized Quote quote(String key) {
        if (socket != null && System.nanoTime() - lastFrame > STREAM_TIMEOUT) {
            WebSocket expired = socket;
            expired.abort();
            disconnected(expired);
        }
        if (!subscribed.remove(key)) {
            if (subscribed.size() == MAX_SYMBOLS) {
                String removed = subscribed.removeFirst();
                ticks.remove(removed);
                if (socket != null) send(socket, "unsub", Set.of(removed));
            }
            if (socket != null) send(socket, "sub", Set.of(key));
        }
        subscribed.add(key);
        if (socket == null && !connecting && System.nanoTime() - retryAt >= 0) {
            connecting = true;
            CompletableFuture.runAsync(this::connect);
        }
        Tick tick = ticks.get(key);
        var status = statuses.get(key.substring(0, key.indexOf('|')));
        return new Quote(tick == null ? null : tick.price(), tick == null ? null : tick.previousClose(),
                tick == null ? null : tick.time(), status == null ? "UNKNOWN" : status.name(),
                socket != null, connecting ? "Connecting to Upstox…" : message);
    }

    private void connect() {
        try {
            http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(8))
                    .buildAsync(authorization.get(), new Listener())
                    .exceptionally(error -> {
                        connectFailed("Upstox stream unavailable. Retrying shortly.");
                        return null;
                    });
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            connectFailed("Upstox connection interrupted. Retrying shortly.");
        } catch (IOException | RuntimeException ex) {
            connectFailed(ex instanceof IOException ? ex.getMessage() : "Upstox stream unavailable. Retrying shortly.");
        }
    }

    private synchronized void connectFailed(String reason) {
        connecting = false;
        retryAt = System.nanoTime() + RETRY_DELAY;
        message = reason;
    }

    private synchronized void opened(WebSocket opened) {
        socket = opened;
        connecting = false;
        message = "";
        lastFrame = System.nanoTime();
        ticks.clear();
        statuses.clear();
        sends = CompletableFuture.completedFuture(null);
        send(opened, "sub", Set.copyOf(subscribed));
    }

    private void send(WebSocket target, String method, Set<String> keys) {
        var command = Map.of("guid", UUID.randomUUID().toString(), "method", method,
                "data", Map.of("instrumentKeys", keys, "mode", "ltpc"));
        byte[] bytes = JSON.toJson(command).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        sends = sends.thenCompose(ignored -> target.sendBinary(ByteBuffer.wrap(bytes), true))
                .exceptionally(error -> {
                    target.abort();
                    disconnected(target);
                    return null;
                });
    }

    private synchronized void disconnected(WebSocket closed) {
        if (socket == closed) {
            socket = null;
            statuses.clear();
            connectFailed("Upstox stream disconnected. Retrying shortly.");
        }
    }

    private synchronized void received(WebSocket from, byte[] bytes) throws IOException {
        if (socket != from) {
            return;
        }
        lastFrame = System.nanoTime();
        var response = MarketDataFeedV3.FeedResponse.parseFrom(bytes);
        if (response.hasMarketInfo()) {
            statuses.putAll(response.getMarketInfo().getSegmentStatusMap());
        }
        response.getFeedsMap().forEach((key, feed) -> {
            if (subscribed.contains(key) && feed.hasLtpc()) {
                Tick tick = tick(feed.getLtpc());
                if (tick != null) {
                    ticks.merge(key, tick, (old, incoming) -> incoming.time() >= old.time() ? incoming : old);
                }
            }
        });
    }

    private synchronized void heartbeat(WebSocket from) {
        if (socket == from) lastFrame = System.nanoTime();
    }

    static Tick tick(MarketDataFeedV3.LTPC price) {
        if (!Double.isFinite(price.getLtp()) || price.getLtp() <= 0 || price.getLtt() <= 0) {
            return null;
        }
        return new Tick(price.getLtp(), Double.isFinite(price.getCp()) ? price.getCp() : 0, price.getLtt());
    }

    private final class Listener implements WebSocket.Listener {
        private final ByteArrayOutputStream frame = new ByteArrayOutputStream();

        @Override
        public void onOpen(WebSocket webSocket) {
            opened(webSocket);
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            if (data.remaining() > MAX_MESSAGE_BYTES - frame.size()) {
                webSocket.abort();
                disconnected(webSocket);
                return null;
            }
            byte[] part = new byte[data.remaining()];
            data.get(part);
            frame.writeBytes(part);
            if (last) {
                try {
                    received(webSocket, frame.toByteArray());
                } catch (IOException ex) {
                    webSocket.abort();
                    disconnected(webSocket);
                    return null;
                }
                frame.reset();
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            disconnected(webSocket);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            heartbeat(webSocket);
            return WebSocket.Listener.super.onPing(webSocket, message);
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            disconnected(webSocket);
        }
    }
}
