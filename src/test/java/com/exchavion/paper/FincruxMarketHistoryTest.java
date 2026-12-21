package com.exchavion.paper;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class FincruxMarketHistoryTest {
    @Test
    void historicalDashboardUsesOneDirectoryAndOneCompletedDailyChartRequest() throws Exception {
        var calls = new CopyOnWriteArrayList<String>();
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            try (exchange) {
                calls.add(exchange.getRequestURI().toString());
                String data = exchange.getRequestURI().getPath().equals("/api/all_companies") ? """
                        {"success":"true","data":[{"trading_symbol":"TEST","name":"Test Company"}]}
                        """ : """
                        {"success":true,"data":[
                          {"time":"2026-12-21","open":133,"high":134,"low":132,"close":133.50},
                          {"time":"2026-12-18","open":121,"high":124,"low":118,"close":122.50},
                          {"time":"2026-12-17","open":120,"high":123,"low":118,"close":121.25}
                        ]}
                        """;
                byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        upstream.start();
        Clock clock = Clock.fixed(Instant.parse("2026-12-21T06:00:00Z"), UpstoxMarketData.INDIA);
        var history = new FincruxMarketHistory("fixture-key", URI.create(base(upstream) + "/"), clock);
        var dashboard = PaperDashboard.start(0, null, history);
        try (var client = HttpClient.newHttpClient()) {
            String origin = base(dashboard);
            assertTrue(get(client, origin + "/market").body().contains("data-market-mode=\"fincrux\""));
            var search = get(client, origin + "/market/instruments?q=Test+Company");
            assertEquals(200, search.statusCode());
            assertTrue(search.body().contains("\"symbol\":\"TEST\""));
            assertEquals(200, get(client, origin + "/market/instruments?q=TEST").statusCode());

            var month = get(client, origin + "/market/chart?key=TEST&range=1M");
            assertEquals(200, month.statusCode());
            assertTrue(month.body().indexOf("121.25") < month.body().indexOf("122.50"));
            assertTrue(month.body().contains("121.25") && month.body().contains("122.50"));
            assertFalse(month.body().contains("133.50"));
            assertFalse(month.body().contains("fixture-key"));
            assertEquals(month.body(), get(client, origin + "/market/chart?key=TEST&range=1W").body());
            assertEquals(404, get(client, origin + "/market/quote?key=TEST").statusCode());
            assertEquals(List.of("/api/all_companies?api_key=fixture-key",
                    "/api/historicals/TEST?interval=day&from_date=2026-11-05&to_date=2026-12-20&api_key=fixture-key"), calls);
        } finally {
            dashboard.stop(0);
            upstream.stop(0);
        }
    }

    private static String base(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
