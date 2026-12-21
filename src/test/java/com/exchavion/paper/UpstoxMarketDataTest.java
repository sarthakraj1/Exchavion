package com.exchavion.paper;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class UpstoxMarketDataTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-21T05:00:00Z"), UpstoxMarketData.INDIA);

    @Test
    void findsBothListingsAndRequestsTheCorrectHistoryForEachExchange() throws Exception {
        var requests = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String uri = exchange.getRequestURI().toString();
                requests.add(exchange.getRequestHeaders().getFirst("Authorization") + " " + uri);
                if (uri.startsWith("/v2/instruments/search?")) {
                    answer(exchange, """
                            {"status":"success","data":[
                              {"instrument_key":"NSE_EQ|INE123A01010","segment":"NSE_EQ","exchange":"NSE",
                               "trading_symbol":"TEST","name":"Test Company","instrument_type":"EQ"},
                              {"instrument_key":"BSE_EQ|INE123A01010","segment":"BSE_EQ","exchange":"BSE",
                               "trading_symbol":"TEST","name":"Test Company","instrument_type":"A"}
                            ]}
                            """);
                } else if (uri.contains("intraday")) {
                    answer(exchange, """
                            {"status":"success","data":{"candles":[
                              ["2026-12-21T10:00:00+05:30",122,125,121,124,10],
                              ["2026-12-21T09:45:00+05:30",120,122,119,122,25]
                            ]}}
                            """);
                } else {
                    answer(exchange, """
                            {"status":"success","data":{"candles":[
                              ["2026-12-18T14:15:00+05:30",118,120,117,119,10]
                            ]}}
                            """);
                }
            }
        });
        server.start();
        try {
            var data = new UpstoxMarketData("fixture-token",
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), CLOCK);
            var matches = data.search("Test Company");
            assertEquals(List.of("BSE", "NSE"), matches.stream().map(UpstoxMarketData.Instrument::exchange).toList());
            assertEquals(List.of("BSE_EQ|INE123A01010", "NSE_EQ|INE123A01010"),
                    matches.stream().map(UpstoxMarketData.Instrument::key).toList());
            var oneDay = data.chart(matches.getFirst().key(), "1D");
            assertEquals("2026-12-21", oneDay.sessionDate());
            assertEquals(List.of("122", "124"), oneDay.candles().stream().map(candle -> candle.close().toPlainString()).toList());
            assertSame(oneDay, data.chart(matches.getFirst().key(), "1D"));
            assertEquals(3, data.chart(matches.getLast().key(), "1W").candles().size());
            assertEquals(List.of(
                    "Bearer fixture-token /v2/instruments/search?query=Test+Company&exchanges=NSE,BSE&segments=EQ&records=30",
                    "Bearer fixture-token /v3/historical-candle/intraday/BSE_EQ%7CINE123A01010/minutes/15",
                    "Bearer fixture-token /v3/historical-candle/intraday/NSE_EQ%7CINE123A01010/hours/1",
                    "Bearer fixture-token /v3/historical-candle/NSE_EQ%7CINE123A01010/hours/1/2026-12-21/2026-12-14"),
                    requests);
            assertThrows(IllegalArgumentException.class, () -> data.chart("NSE_FO|123", "1D"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void browsesBothExchangesAndRepairsTheLatestSessionWhenUpstoxHistoryLags() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith(".json.gz")) {
                    assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
                    String market = path.substring(1, 4);
                    exchange.sendResponseHeaders(200, 0);
                    try (var gzip = new GZIPOutputStream(exchange.getResponseBody())) {
                        gzip.write("""
                                [{"instrument_key":"%s_EQ|INE123A01010","trading_symbol":"TEST","name":"Test Company"},
                                 {"instrument_key":"%s_EQ|INE423A07591","trading_symbol":"TEST-BOND","name":"Test Bond"}]
                                """.formatted(market, market).getBytes(StandardCharsets.UTF_8));
                    }
                } else if (path.endsWith("/ltp")) {
                    answer(exchange, """
                            {"status":"success","data":{"NSE_EQ:TEST":{
                              "instrument_token":"NSE_EQ|INE123A01010","last_price":124}}}
                            """);
                } else if (path.endsWith("/ohlc")) {
                    answer(exchange, """
                            {"status":"success","data":{"NSE_EQ:TEST":{"instrument_token":"NSE_EQ|INE123A01010",
                              "live_ohlc":{"ts":1797791400000,"open":120,"high":125,"low":119,"close":124}}}}
                            """);
                } else if (path.contains("intraday")) {
                    answer(exchange, """
                            {"status":"success","data":{"candles":[]}}
                            """);
                } else if (path.startsWith("/v8/")) {
                    answer(exchange, """
                            {"chart":{"result":[{
                              "meta":{"symbol":"TEST.NS","currency":"INR"},
                              "timestamp":[1797824700],
                              "indicators":{"quote":[{"open":[120],"high":[125],"low":[119],"close":[124]}]}
                            }]}}
                            """);
                } else {
                    answer(exchange, """
                            {"status":"success","data":{"candles":[["2026-12-18T09:15:00+05:30",118,120,117,119,10]]}}
                            """);
                }
            }
        });
        server.start();
        try {
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            var nextDay = Clock.fixed(Instant.parse("2026-12-21T19:00:00Z"), UpstoxMarketData.INDIA);
            var data = new UpstoxMarketData("fixture-token", base, nextDay, base, new YahooMarketData(base));
            var all = data.browse("ALL", "", 0);
            assertEquals(List.of("BSE", "NSE"), all.instruments().stream().map(UpstoxMarketData.Instrument::exchange).toList());
            assertEquals(2, all.total());
            assertEquals(1, data.browse("BSE", "test company", 0).total());
            assertTrue(data.browse("ALL", "", 50).instruments().isEmpty());

            String nse = all.instruments().getLast().key();
            assertEquals(Map.of(nse, new BigDecimal("124")), data.lastPrices(List.of(nse)));
            var oneDay = data.chart(nse, "1D");
            assertEquals("2026-12-21", oneDay.sessionDate());
            assertEquals(1, oneDay.candles().size());
            assertTrue(oneDay.yahooFallback());
            var month = data.chart(nse, "1M");
            assertEquals("2026-12-21", month.sessionDate());
            assertEquals(2, month.candles().size());
            assertFalse(month.yahooFallback());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void decodesUpstoxBinaryQuotesAndIgnoresMissingPrices() throws IOException {
        var response = MarketDataFeedV3.FeedResponse.newBuilder()
                .putFeeds("BSE_EQ|INE123A01010", MarketDataFeedV3.Feed.newBuilder()
                        .setLtpc(MarketDataFeedV3.LTPC.newBuilder().setLtp(124.50).setCp(120)
                                .setLtt(Instant.parse("2026-12-21T05:00:00Z").toEpochMilli()))
                        .build())
                .build();
        var decoded = MarketDataFeedV3.FeedResponse.parseFrom(response.toByteArray());
        var tick = UpstoxQuoteStream.tick(decoded.getFeedsOrThrow("BSE_EQ|INE123A01010").getLtpc());
        assertEquals(124.50, tick.price());
        assertEquals(120.0, tick.previousClose());
        assertEquals(Instant.parse("2026-12-21T05:00:00Z"), Instant.ofEpochMilli(tick.time()));
        assertNull(UpstoxQuoteStream.tick(MarketDataFeedV3.LTPC.getDefaultInstance()));
    }

    private static void answer(HttpExchange exchange, String body) throws IOException {
        byte[] content = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, content.length);
        exchange.getResponseBody().write(content);
    }
}
