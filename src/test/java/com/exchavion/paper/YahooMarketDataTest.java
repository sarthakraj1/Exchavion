package com.exchavion.paper;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class YahooMarketDataTest {
    @Test
    void dashboardShowsIndianAndUsListingsAndCachesChartAndQuote() throws Exception {
        var chartRequests = Collections.synchronizedList(new ArrayList<String>());
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/v1/finance/search", exchange -> {
            try (exchange) {
                byte[] body = """
                        {"quotes":[
                          {"symbol":"RELIANCE.NS","quoteType":"EQUITY","longname":"Reliance Industries"},
                          {"symbol":"RELIANCE.BO","quoteType":"EQUITY","shortname":"Reliance Industries"},
                          {"symbol":"NVDA","quoteType":"EQUITY","exchange":"NMS","longname":"NVIDIA Corporation"},
                          {"symbol":"NVDA.TO","quoteType":"EQUITY","exchange":"TOR"},
                          {"symbol":"SPY","quoteType":"ETF","exchange":"PCX"},
                          {"symbol":"^NSEI","quoteType":"INDEX"}
                        ]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        upstream.createContext("/v8/finance/chart/", exchange -> {
            try (exchange) {
                URI request = exchange.getRequestURI();
                chartRequests.add(request.toString());
                String path = request.getPath();
                String symbol = path.substring(path.lastIndexOf('/') + 1);
                String currency = symbol.equals("NVDA") ? "USD" : "INR";
                byte[] body = """
                        {"chart":{"result":[{
                          "meta":{"symbol":"%s","currency":"%s","exchangeName":"NMS","instrumentType":"EQUITY",
                                  "regularMarketPrice":1230.4,
                                  "regularMarketTime":1797846318,"regularMarketChangePercent":-1.252},
                          "timestamp":[1797824700,1797825600],
                          "indicators":{"quote":[{"open":[1230,null],"high":[1232,null],
                                                 "low":[1229,null],"close":[1230.4,null]}]}
                        }],"error":null}}
                        """.formatted(symbol, currency).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        upstream.start();
        try (var client = HttpClient.newHttpClient()) {
            var yahoo = new YahooMarketData(URI.create("http://127.0.0.1:" + upstream.getAddress().getPort() + "/"));
            var app = PaperDashboard.start(0, null, null, yahoo, InstantSource.system());
            try {
                String base = "http://127.0.0.1:" + app.getAddress().getPort();
                assertTrue(get(client, base + "/market").body().contains("data-market-mode=\"yahoo\""));
                var matches = JsonParser.parseString(get(client, base + "/market/instruments?q=Reliance").body())
                        .getAsJsonArray();
                assertEquals(3, matches.size());
                assertEquals("NSE", matches.get(0).getAsJsonObject().get("exchange").getAsString());
                assertEquals("BSE", matches.get(1).getAsJsonObject().get("exchange").getAsString());
                assertEquals("Nasdaq", matches.get(2).getAsJsonObject().get("exchange").getAsString());

                var nse = get(client, base + "/market/chart?key=RELIANCE.NS&range=1D");
                assertEquals(200, nse.statusCode());
                var chart = JsonParser.parseString(nse.body()).getAsJsonObject();
                assertEquals("INR", chart.getAsJsonObject("quote").get("currency").getAsString());
                assertEquals(1, chart.getAsJsonArray("candles").size());
                assertEquals(1797824700000L, chart.getAsJsonArray("candles").get(0).getAsJsonObject()
                        .get("timestamp").getAsLong());
                var quote = get(client, base + "/market/quote?key=RELIANCE.NS");
                assertEquals(200, quote.statusCode());
                assertEquals(1797846318000L,
                        JsonParser.parseString(quote.body()).getAsJsonObject().get("lastTradeTime").getAsLong());
                assertEquals(200, get(client, base + "/market/chart?key=RELIANCE.BO&range=1W").statusCode());
                assertEquals(200, get(client, base + "/market/chart?key=RELIANCE.BO&range=1M").statusCode());
                var us = get(client, base + "/market/chart?key=NVDA&range=1D");
                assertEquals(200, us.statusCode());
                assertEquals("USD", JsonParser.parseString(us.body()).getAsJsonObject()
                        .getAsJsonObject("quote").get("currency").getAsString());
                assertEquals(400, get(client, base + "/market/chart?key=NVDA.TO&range=1D").statusCode());
                assertEquals(400, get(client, base + "/market/chart?key=RELIANCE.NS&range=10Y").statusCode());
                assertTrue(get(client, base + "/sample-quotes").body().contains("Publish sample quote"));
                assertEquals(List.of(
                        "/v8/finance/chart/RELIANCE.NS?range=1d&interval=15m&includePrePost=false",
                        "/v8/finance/chart/RELIANCE.BO?range=5d&interval=60m&includePrePost=false",
                        "/v8/finance/chart/RELIANCE.BO?range=1mo&interval=1d&includePrePost=false",
                        "/v8/finance/chart/NVDA?range=1d&interval=15m&includePrePost=false"), chartRequests);
            } finally {
                app.stop(0);
            }
        } finally {
            upstream.stop(0);
        }
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
