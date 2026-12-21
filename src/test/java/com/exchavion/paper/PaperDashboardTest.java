package com.exchavion.paper;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class PaperDashboardTest {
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
            assertTrue(marketPage.body().contains("data-market-configured=\"false\""));
            assertEquals(503, get(client, base + "/market/quote").statusCode());
            var tokenField = Pattern.compile("name=\"token\" value=\"([^\"]+)\"").matcher(initial.body());
            assertTrue(tokenField.find());
            String token = tokenField.group(1);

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

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient client, String url, String form) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
