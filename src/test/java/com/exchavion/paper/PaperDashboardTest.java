package com.exchavion.paper;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class PaperDashboardTest {
    private static final Pattern TOKEN_FIELD = Pattern.compile("name=\"token\" value=\"([^\"]+)\"");

    @Test
    void servesTheDashboardAndUpdatesItAfterOrdersFillOrCancel() throws Exception {
        var server = PaperDashboard.start(0);
        try (var client = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var initial = get(client, base + "/");
            assertEquals(200, initial.statusCode());
            assertTrue(initial.body().contains("$25,000.00"));
            assertTrue(initial.body().contains("data-demo-price=\"101.38\""));
            assertTrue(initial.body().contains("+$55.20"));
            assertTrue(initial.body().contains("-$40.50"));
            assertTrue(initial.body().contains("No fills yet"));
            assertEquals(200, get(client, base + "/dashboard.css").statusCode());
            var script = get(client, base + "/dashboard.js");
            assertEquals(200, script.statusCode());
            assertTrue(script.headers().firstValue("Content-Type").orElseThrow().startsWith("text/javascript"));
            assertTrue(initial.body().contains("data-chart-symbol=\"ABC\""));
            var marketPage = get(client, base + "/market");
            assertEquals(200, marketPage.statusCode());
            assertTrue(marketPage.body().contains("data-market-mode=\"unconfigured\""));
            assertEquals(503, get(client, base + "/market/quote").statusCode());
            String token = token(initial.body());

            String ticket = "token=" + token + "&symbol=ABC&view=ABC&side=BUY&type=LIMIT";
            var rejected = post(client, base + "/orders", ticket + "&quantity=1000&price=101.50");
            assertEquals(422, rejected.statusCode());
            assertTrue(rejected.body().contains("Insufficient available cash"));
            assertTrue(rejected.body().contains("$25,000.00"));

            var partial = post(client, base + "/orders", ticket + "&quantity=15&price=101.50");
            assertEquals(303, partial.statusCode());
            String updated = get(client, base + partial.headers().firstValue("Location").orElseThrow()).body();
            assertTrue(updated.contains("Filled 10 shares. 5 are still open."));
            assertTrue(updated.contains("$23,985.00"));
            assertTrue(updated.contains("$507.50"));
            assertTrue(updated.contains("$23,477.50"));
            assertTrue(updated.contains("+$54.00"));
            assertTrue(updated.contains("Cancel ABC order P-1"));
            assertTrue(updated.contains("<tbody><tr><th scope=\"row\">ABC</th><td><span class=\"buy\">Buy</span></td><td>$101.50</td><td>10</td>"));

            var cancel = post(client, base + "/cancel", "token=" + token + "&view=XYZ&symbol=ABC&id=P-1");
            assertEquals(303, cancel.statusCode());
            String afterCancel = get(client, base + cancel.headers().firstValue("Location").orElseThrow()).body();
            assertTrue(afterCancel.contains("Order P-1 cancelled."));
            assertTrue(afterCancel.contains("No open orders"));
            assertTrue(afterCancel.contains("data-symbol=\"XYZ\" aria-current=\"page\""));
            assertTrue(afterCancel.contains("data-chart-symbol=\"XYZ\""));
            assertTrue(afterCancel.contains("$23,985.00"));
            assertFalse(afterCancel.contains("$507.50"));

            var market = post(client, base + "/orders",
                    "token=" + token + "&symbol=XYZ&side=SELL&type=MARKET&quantity=2");
            assertEquals(303, market.statusCode());
            String afterMarket = get(client, base + market.headers().firstValue("Location").orElseThrow()).body();
            assertTrue(afterMarket.contains("Filled 2 shares in 1 trade."));
            assertTrue(afterMarket.contains("$24,081.50"));
            assertTrue(afterMarket.contains("-$3.50"));
            assertTrue(afterMarket.contains("-$37.26"));
            assertTrue(afterMarket.contains("<tbody><tr><th scope=\"row\">XYZ</th><td><span class=\"sell\">Sell</span></td><td>$48.25</td><td>2</td>"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sampleQuotesDriveMarketAndLimitOrdersThroughTheDashboard() throws Exception {
        var server = PaperDashboard.start(0);
        try (var client = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String path = base + "/sample-quotes";
            var initial = get(client, path);
            assertEquals(200, initial.statusCode());
            assertTrue(initial.body().contains("id=\"sample-holdings\">20"));
            assertTrue(initial.body().contains("<th scope=\"row\">Ask</th><td>₹100.00</td><td>6</td>"));
            String auth = "token=" + token(initial.body());
            String buy = auth + "&side=BUY&quantity=10";

            String afterMarket = submitAndRead(client, base, "/sample-quotes/orders", buy + "&type=MARKET");
            assertTrue(afterMarket.contains("Filled 6 shares. The remaining 4 were cancelled."));
            assertTrue(afterMarket.contains("id=\"sample-holdings\">26"));
            assertTrue(afterMarket.contains("No open orders"));
            assertTrue(afterMarket.contains("<th scope=\"row\">Ask</th><td>₹100.00</td><td>0</td>"));

            var crossed = post(client, path + "/publish", auth + "&bidPrice=101&bidShares=6&askPrice=100&askShares=6");
            assertEquals(422, crossed.statusCode());
            assertTrue(crossed.body().contains("Quote bid cannot exceed its ask"));
            assertTrue(crossed.body().contains("<th scope=\"row\">Ask</th><td>₹100.00</td><td>0</td>"));

            submitAndRead(client, base, "/sample-quotes/publish", auth + "&bidPrice=99&bidShares=6&askPrice=100&askShares=6");
            String afterLimit = submitAndRead(client, base, "/sample-quotes/orders", buy + "&type=LIMIT&price=100");
            assertTrue(afterLimit.contains("Filled 6 shares. 4 are still open."));
            assertTrue(afterLimit.contains("id=\"sample-reserved\">₹400.00"));
            assertTrue(afterLimit.contains("Cancel order Q-2"));

            String updated = submitAndRead(client, base, "/sample-quotes/publish",
                    auth + "&bidPrice=98&bidShares=6&askPrice=99&askShares=4");
            assertTrue(updated.contains("Filled 1 waiting order."));
            assertTrue(updated.contains("id=\"sample-holdings\">36"));
            assertTrue(updated.contains("id=\"sample-reserved\">₹0.00"));
            assertTrue(updated.contains("No open orders"));
            assertTrue(updated.contains("<td>₹99.00</td><td>4</td>"));
            assertTrue(get(client, base + "/").body().contains("$25,000.00"));

            String waiting = submitAndRead(client, base, "/sample-quotes/orders", buy + "&type=LIMIT&price=98");
            assertTrue(waiting.contains("id=\"sample-reserved\">₹980.00"));
            String cancelled = submitAndRead(client, base, "/sample-quotes/cancel", auth + "&id=Q-3");
            assertTrue(cancelled.contains("Order Q-3 cancelled."));
            assertTrue(cancelled.contains("id=\"sample-reserved\">₹0.00"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void expiredSampleQuoteBlocksFillsUntilTheUserPublishesAFreshQuote() throws Exception {
        var now = new AtomicReference<>(Instant.EPOCH);
        var server = PaperDashboard.start(0, null, null, now::get);
        try (var client = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String path = base + "/sample-quotes";
            String initial = get(client, path).body();
            assertTrue(initial.contains("data-remaining-ms=\"60000\">Quote is fresh"));
            assertEquals(200, get(client, base + "/sample-quotes.js").statusCode());
            String auth = "token=" + token(initial);

            now.set(Instant.EPOCH.plusSeconds(60));
            var blocked = post(client, path + "/orders", auth + "&side=BUY&type=MARKET&quantity=1");
            assertEquals(422, blocked.statusCode());
            assertTrue(blocked.body().contains("No fresh quote for ABC"));
            assertTrue(blocked.body().contains("data-remaining-ms=\"0\">Quote is stale"));
            assertTrue(blocked.body().contains("id=\"sample-holdings\">20"));
            assertTrue(blocked.body().contains("No fills yet"));

            String waiting = submitAndRead(client, base, "/sample-quotes/orders",
                    auth + "&side=BUY&type=LIMIT&quantity=1&price=100");
            assertTrue(waiting.contains("Order Q-1 is open."));
            assertTrue(waiting.contains("id=\"sample-reserved\">₹100.00"));
            assertTrue(waiting.contains("No fills yet"));

            String afterPublish = submitAndRead(client, base, "/sample-quotes/publish",
                    auth + "&bidPrice=98&bidShares=6&askPrice=99&askShares=4");
            assertTrue(afterPublish.contains("Filled 1 waiting order."));
            assertTrue(afterPublish.contains("data-remaining-ms=\"60000\">Quote is fresh"));
            assertTrue(afterPublish.contains("id=\"sample-holdings\">21"));
            assertTrue(afterPublish.contains("id=\"sample-reserved\">₹0.00"));
            assertTrue(afterPublish.contains("<td>₹99.00</td><td>1</td>"));
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @CsvSource({"disconnect, reconnect, Feed is disconnected", "close, open, Market is closed"})
    void sampleDashboardPausesFillsImmediatelyAndRequiresANewQuoteAfterRecovery(
            String pause, String resume, String pausedStatus) throws Exception {
        var now = new AtomicReference<>(Instant.EPOCH);
        var server = PaperDashboard.start(0, null, null, now::get);
        try (var client = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String path = base + "/sample-quotes";
            String auth = "token=" + token(get(client, path).body());
            String buy = auth + "&side=BUY&quantity=1";
            String quote = auth + "&bidPrice=98&bidShares=6&askPrice=99&askShares=4";

            now.set(Instant.EPOCH.plusSeconds(1));
            String paused = submitAndRead(client, base, "/sample-quotes/state", auth + "&action=" + pause);
            assertTrue(paused.contains("data-remaining-ms=\"59000\">" + pausedStatus));
            var market = post(client, path + "/orders", buy + "&type=MARKET");
            assertEquals(422, market.statusCode());
            assertTrue(market.body().contains("No fresh quote for ABC. " + pausedStatus));
            String waiting = submitAndRead(client, base, "/sample-quotes/orders", buy + "&type=LIMIT&price=100");
            assertTrue(waiting.contains("id=\"sample-reserved\">₹100.00"));
            assertTrue(waiting.contains("No fills yet"));

            now.set(Instant.EPOCH.plusSeconds(2));
            var blockedQuote = post(client, path + "/publish", quote);
            assertEquals(422, blockedQuote.statusCode());
            assertTrue(blockedQuote.body().contains("No fills yet"));
            assertTrue(blockedQuote.body().contains("id=\"sample-holdings\">20"));

            String resumed = submitAndRead(client, base, "/sample-quotes/state", auth + "&action=" + resume);
            assertTrue(resumed.contains("Waiting for a new quote"));
            assertTrue(resumed.contains("No fills yet"));
            assertEquals(422, post(client, path + "/orders", buy + "&type=MARKET").statusCode());

            now.set(Instant.EPOCH.plusSeconds(3));
            String filled = submitAndRead(client, base, "/sample-quotes/publish", quote);
            assertTrue(filled.contains("Filled 1 waiting order."));
            assertTrue(filled.contains("id=\"sample-holdings\">21"));
            assertTrue(filled.contains("id=\"sample-reserved\">₹0.00"));
            assertTrue(filled.contains("<td>₹99.00</td><td>1</td>"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sampleStocksShareBuyingPowerAndKeepSeparateQuotesAndPositions() throws Exception {
        var now = new AtomicReference<>(Instant.EPOCH);
        var server = PaperDashboard.start(0, null, null, now::get);
        try (var client = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String path = base + "/sample-quotes";
            String auth = "token=" + token(get(client, path).body());
            String xyzBuy = auth + "&symbol=XYZ&side=BUY&type=MARKET&quantity=6";

            String reserved = submitAndRead(client, base, "/sample-quotes/orders",
                    auth + "&symbol=ABC&side=BUY&type=LIMIT&quantity=250&price=99");
            assertTrue(reserved.contains("Order Q-1 is open."));
            assertTrue(reserved.contains("id=\"sample-reserved\">₹24,750.00"));
            String xyz = get(client, path + "?symbol=XYZ").body();
            assertTrue(xyz.contains("symbol=XYZ\" aria-current=\"page\""));
            assertTrue(xyz.contains("XYZ shares held"));
            assertTrue(xyz.contains("id=\"sample-available\">₹250.00"));
            assertTrue(xyz.contains("No open orders"));
            var blocked = post(client, path + "/orders", xyzBuy);
            assertEquals(422, blocked.statusCode());
            assertTrue(blocked.body().contains("Insufficient available cash"));
            assertTrue(blocked.body().contains("XYZ shares held"));

            String cancelled = submitAndRead(client, base, "/sample-quotes/cancel",
                    auth + "&symbol=ABC&id=Q-1");
            assertTrue(cancelled.contains("id=\"sample-available\">₹25,000.00"));
            String filled = submitAndRead(client, base, "/sample-quotes/orders", xyzBuy);
            assertTrue(filled.contains("XYZ shares held"));
            assertTrue(filled.contains("id=\"sample-holdings\">16"));
            assertTrue(filled.contains("<td>₹50.00</td><td>6</td>"));
            String abc = get(client, path + "?symbol=ABC").body();
            assertTrue(abc.contains("id=\"sample-holdings\">20"));
            assertTrue(abc.contains("id=\"sample-available\">₹24,700.00"));
            assertTrue(abc.contains("No fills yet"));
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @CsvSource({"NSE", "BSE"})
    void marketPaperTicketWaitsForLiveDepthAndFillsOnlyInTheSimulator(String listingExchange) throws Exception {
        String segment = listingExchange + "_EQ";
        String key = segment + "|INE002A01018";
        var time = new AtomicReference<>(Instant.parse("2026-12-22T04:00:00Z"));
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/v2/instruments/search", exchange -> {
            try (exchange) {
                byte[] result = """
                        {"status":"success","data":[{"instrument_key":"%s",
                        "segment":"%s","exchange":"%s","trading_symbol":"RELIANCE","name":"Reliance Industries"}]}
                        """.formatted(key, segment, listingExchange).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, result.length);
                exchange.getResponseBody().write(result);
            }
        });
        upstream.start();
        try (var client = HttpClient.newHttpClient()) {
            var stream = new UpstoxQuoteStream(client, () -> {
                throw new AssertionError("Fixture supplies an open socket");
            }, time::get);
            var socket = (WebSocket) Proxy.newProxyInstance(WebSocket.class.getClassLoader(),
                    new Class<?>[]{WebSocket.class}, (proxy, method, args) -> {
                        if (method.getName().equals("sendBinary")) return CompletableFuture.completedFuture(proxy);
                        throw new UnsupportedOperationException(method.getName());
                    });
            stream.opened(socket);
            URI api = URI.create("http://127.0.0.1:" + upstream.getAddress().getPort() + "/");
            var live = new UpstoxMarketData("fixture-token", api, Clock.fixed(time.get(), UpstoxMarketData.INDIA),
                    api, new YahooMarketData(api), stream);
            var server = PaperDashboard.start(0, live, null, time::get);
            try {
                String base = "http://127.0.0.1:" + server.getAddress().getPort();
                String encoded = URLEncoder.encode(key, StandardCharsets.UTF_8);
                String quoteUrl = base + "/market/quote?key=" + encoded;
                String orderUrl = base + "/market/paper/orders";
                String auth = "token=" + token(get(client, base + "/market").body());
                assertEquals(200, get(client, base + "/market/instruments?q=RELIANCE").statusCode());
                assertEquals(200, get(client, quoteUrl).statusCode());
                stream.received(socket, MarketDataFeedV3.FeedResponse.newBuilder()
                        .setMarketInfo(MarketDataFeedV3.MarketInfo.newBuilder()
                                .putSegmentStatus(segment, MarketDataFeedV3.MarketStatus.NORMAL_OPEN)).build().toByteArray());
                assertEquals(403, post(client, orderUrl, "token=invalid").statusCode());
                String form = auth + "&symbol=" + encoded + "&side=BUY&quantity=2";
                assertEquals(422, post(client, orderUrl, form + "&type=MARKET").statusCode());
                assertEquals(200, post(client, orderUrl, form + "&type=LIMIT&price=100").statusCode());

                long now = time.updateAndGet(value -> value.plusMillis(1)).toEpochMilli();
                var level = MarketDataFeedV3.MarketLevel.newBuilder().addBidAskQuote(
                        MarketDataFeedV3.Quote.newBuilder().setBidP(98).setBidQ(5).setAskP(99).setAskQ(1));
                var market = MarketDataFeedV3.MarketFullFeed.newBuilder().setMarketLevel(level)
                        .setLtpc(MarketDataFeedV3.LTPC.newBuilder().setLtp(98.5).setLtt(now));
                var feed = MarketDataFeedV3.Feed.newBuilder().setFullFeed(
                        MarketDataFeedV3.FullFeed.newBuilder().setMarketFF(market));
                var frame = MarketDataFeedV3.FeedResponse.newBuilder().setCurrentTs(now).putFeeds(key, feed.build());
                stream.received(socket, frame.setType(MarketDataFeedV3.Type.initial_feed).build().toByteArray());
                assertTrue(get(client, quoteUrl).body().contains("\"remaining\":2"));
                stream.received(socket, frame.setType(MarketDataFeedV3.Type.live_feed).build().toByteArray());
                var quote = JsonParser.parseString(get(client, quoteUrl).body()).getAsJsonObject();
                assertEquals(98.5, quote.get("price").getAsDouble());
                assertEquals(now, quote.get("lastTradeTime").getAsLong());
                var paper = quote.getAsJsonObject("paper");
                assertEquals(1, paper.get("shares").getAsInt());
                assertEquals(99.0, paper.getAsJsonArray("fills").get(0).getAsJsonObject().get("price").getAsDouble());
                assertEquals(1, paper.getAsJsonArray("orders").get(0).getAsJsonObject().get("remaining").getAsInt());
                assertEquals(200, post(client, base + "/market/paper/cancel",
                        auth + "&symbol=" + encoded + "&id=U-1").statusCode());
                assertTrue(get(client, base + "/sample-quotes").body().contains("No fills yet"));
            } finally {
                server.stop(0);
            }
        } finally {
            upstream.stop(0);
        }
    }

    private static String token(String page) {
        var field = TOKEN_FIELD.matcher(page);
        assertTrue(field.find());
        return field.group(1);
    }

    private static String submitAndRead(HttpClient client, String base, String path, String form) throws Exception {
        var response = post(client, base + path, form);
        assertEquals(303, response.statusCode(), response.body());
        return get(client, base + response.headers().firstValue("Location").orElseThrow()).body();
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient client, String url, String form) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
