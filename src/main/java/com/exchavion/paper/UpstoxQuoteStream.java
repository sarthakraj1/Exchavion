package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.Trade;
import com.google.gson.Gson;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

/** Shares one Upstox WebSocket among the local dashboard's recent selections. */
final class UpstoxQuoteStream {
    record Quote(Double price, Double previousClose, Long lastTradeTime, String status, boolean connected,
                 String message, UpstoxPaperTrading.Snapshot paper) {}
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
    private final UpstoxPaperTrading paper;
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
        this(http, authorization, InstantSource.system());
    }

    UpstoxQuoteStream(HttpClient http, Authorization authorization, InstantSource clock) {
        this.http = http;
        this.authorization = authorization;
        paper = new UpstoxPaperTrading(clock);
    }

    synchronized Quote quote(String key) {
        watch(key);
        Tick tick = ticks.get(key);
        var status = status(key);
        return new Quote(tick == null ? null : tick.price(), tick == null ? null : tick.previousClose(),
                tick == null ? null : tick.time(), status == null ? "UNKNOWN" : status.name(),
                socket != null, connecting ? "Connecting to Upstox…" : message, paper.snapshot(key));
    }

    synchronized List<Trade> submitPaperOrder(Order order) {
        watch(order.getSymbol());
        return paper.submit(order);
    }

    synchronized boolean cancelPaperOrder(String key, String orderId) {
        return paper.cancel(key, orderId);
    }

    private void watch(String key) {
        if (socket != null && System.nanoTime() - lastFrame > STREAM_TIMEOUT) {
            WebSocket expired = socket;
            expired.abort();
            disconnected(expired);
        }
        if (!subscribed.contains(key)) {
            if (subscribed.size() == MAX_SYMBOLS) {
                String removed = subscribed.stream().filter(item -> !paper.hasOrders(item)).findFirst()
                        .orElseThrow(() -> new IllegalStateException("Cancel an open paper order before adding another stock."));
                subscribed.remove(removed);
                ticks.remove(removed);
                paper.setMarketOpen(removed, false);
                if (socket != null) send(socket, "unsub", Set.of(removed));
            }
            paper.setMarketOpen(key, status(key) == MarketDataFeedV3.MarketStatus.NORMAL_OPEN);
            if (socket != null) send(socket, "sub", Set.of(key));
        } else {
            subscribed.remove(key);
        }
        subscribed.add(key);
        attemptConnection();
    }

    private void attemptConnection() {
        if (socket == null && !connecting && System.nanoTime() - retryAt >= 0) {
            connecting = true;
            CompletableFuture.runAsync(this::connect);
        }
    }

    private MarketDataFeedV3.MarketStatus status(String key) {
        return statuses.get(key.substring(0, key.indexOf('|')));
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
        if (subscribed.stream().anyMatch(paper::hasOrders)) {
            CompletableFuture.delayedExecutor(RETRY_DELAY, TimeUnit.NANOSECONDS).execute(() -> {
                synchronized (this) {
                    if (subscribed.stream().anyMatch(paper::hasOrders)) attemptConnection();
                }
            });
        }
    }

    synchronized void opened(WebSocket opened) {
        socket = opened;
        connecting = false;
        message = "";
        lastFrame = System.nanoTime();
        ticks.clear();
        statuses.clear();
        paper.setConnected(true);
        subscribed.forEach(key -> paper.setMarketOpen(key, false));
        sends = CompletableFuture.completedFuture(null);
        if (!subscribed.isEmpty()) send(opened, "sub", Set.copyOf(subscribed));
    }

    private void send(WebSocket target, String method, Set<String> keys) {
        var command = Map.of("guid", UUID.randomUUID().toString(), "method", method,
                "data", Map.of("instrumentKeys", keys, "mode", "full"));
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
            paper.setConnected(false);
            connectFailed("Upstox stream disconnected. Retrying shortly.");
        }
    }

    synchronized void received(WebSocket from, byte[] bytes) throws IOException {
        if (socket != from) {
            return;
        }
        lastFrame = System.nanoTime();
        var response = MarketDataFeedV3.FeedResponse.parseFrom(bytes);
        if (response.hasMarketInfo()) {
            statuses.putAll(response.getMarketInfo().getSegmentStatusMap());
            subscribed.forEach(key -> paper.setMarketOpen(key, status(key) == MarketDataFeedV3.MarketStatus.NORMAL_OPEN));
        }
        response.getFeedsMap().forEach((key, feed) -> {
            if (!subscribed.contains(key)) return;
            if (feed.hasFullFeed() && feed.getFullFeed().hasMarketFF()) {
                var full = feed.getFullFeed().getMarketFF();
                storeTick(key, full.getLtpc());
                if (response.getType() == MarketDataFeedV3.Type.live_feed && full.hasMarketLevel()) {
                    paper.update(key, response.getCurrentTs(), full.getMarketLevel());
                }
            } else if (feed.hasLtpc()) {
                storeTick(key, feed.getLtpc());
            }
        });
    }

    private void storeTick(String key, MarketDataFeedV3.LTPC price) {
        Tick tick = tick(price);
        if (tick != null) ticks.merge(key, tick, (old, incoming) -> incoming.time() >= old.time() ? incoming : old);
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
