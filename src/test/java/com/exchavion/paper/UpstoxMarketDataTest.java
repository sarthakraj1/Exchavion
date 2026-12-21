package com.exchavion.paper;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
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
                    "Bearer fixture-token /v3/historical-candle/NSE_EQ%7CINE123A01010/hours/1/2026-12-20/2026-12-14"),
                    requests);
            assertThrows(IllegalArgumentException.class, () -> data.chart("NSE_FO|123", "1D"));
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
