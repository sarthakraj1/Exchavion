package com.exchavion.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class YahooMarketData {
    record Quote(BigDecimal price, BigDecimal changePercent, Long lastTradeTime, String currency) {}
    record Chart(List<UpstoxMarketData.Candle> candles, String sessionDate, Quote quote) {}
    private record ChartRequest(String key, String range) {}
    private record CachedChart(Chart chart, long fetchedAt) {}

    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final Duration CACHE_TTL = Duration.ofSeconds(45);
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final Map<String, String> US_EXCHANGES = Map.of(
            "NMS", "Nasdaq", "NGM", "Nasdaq", "NCM", "Nasdaq",
            "NYQ", "NYSE", "ASE", "NYSE American", "PCX", "NYSE Arca", "BTS", "Cboe BZX");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final URI api;
    private final LinkedHashMap<ChartRequest, CachedChart> charts = new LinkedHashMap<>();

    YahooMarketData() {
        this(URI.create("https://query1.finance.yahoo.com/"));
    }

    YahooMarketData(URI api) {
        this.api = api;
    }

    List<UpstoxMarketData.Instrument> search(String term) throws IOException, InterruptedException {
        String query = term.strip();
        if (query.isEmpty() || query.length() > 50) {
            throw new IllegalArgumentException("Enter a company name or ticker up to 50 characters");
        }
        var results = new LinkedHashMap<String, UpstoxMarketData.Instrument>();
        var matches = fetch("v1/finance/search?q=" + encode(query) + "&quotesCount=25&newsCount=0&region=IN&lang=en-IN")
                .getAsJsonArray("quotes");
        for (var element : matches) {
            var item = element.getAsJsonObject();
            String key = string(item, "symbol");
            if (!"EQUITY".equals(string(item, "quoteType")) || !supportedTicker(key)) continue;
            String exchange = exchange(key, string(item, "exchange"));
            if (exchange == null) continue;
            String symbol = indianTicker(key) ? key.substring(0, key.length() - 3) : key;
            String name = string(item, "longname");
            if (name.isBlank()) name = string(item, "shortname");
            results.putIfAbsent(key, new UpstoxMarketData.Instrument(key, exchange,
                    symbol, name.isBlank() ? symbol : name));
        }
        return List.copyOf(results.values());
    }

    Chart chart(String key, String range) throws IOException, InterruptedException {
        return chart(key, range, false);
    }

    Chart recentIntraday(String key) throws IOException, InterruptedException {
        return chart(key, "1D", true);
    }

    private Chart chart(String key, String range, boolean recentSessions) throws IOException, InterruptedException {
        if (!supportedTicker(key)) throw new IllegalArgumentException("Select a supported stock");
        String parameters = switch (range) {
            case "1D" -> recentSessions ? "range=5d&interval=15m" : "range=1d&interval=15m";
            case "1W" -> "range=5d&interval=60m";
            case "1M" -> "range=1mo&interval=1d";
            default -> throw new IllegalArgumentException("Choose 1D, 1W, or 1M");
        };
        var request = new ChartRequest(key, recentSessions ? "5D_INTRADAY" : range);
        var cached = charts.get(request);
        if (cached != null && System.nanoTime() - cached.fetchedAt() < CACHE_TTL.toNanos()) return cached.chart();

        var result = fetch("v8/finance/chart/" + encode(key) + "?" + parameters + "&includePrePost=false")
                .getAsJsonObject("chart").getAsJsonArray("result");
        if (result == null || result.isEmpty()) throw new IOException("Yahoo Finance has no data for this stock.");
        var payload = result.get(0).getAsJsonObject();
        var meta = payload.getAsJsonObject("meta");
        boolean indian = indianTicker(key);
        String currency = indian ? "INR" : "USD";
        if (!key.equals(string(meta, "symbol")) || !currency.equals(string(meta, "currency"))) {
            throw new IOException("Yahoo Finance returned data for a different listing.");
        }
        if (!indian && (exchange(key, string(meta, "exchangeName")) == null
                || !"EQUITY".equals(string(meta, "instrumentType")))) {
            throw new IllegalArgumentException("Select a U.S. stock from the search results");
        }
        BigDecimal lastPrice = number(meta, "regularMarketPrice");
        BigDecimal lastTime = number(meta, "regularMarketTime");
        Long lastTradeTime = lastTime == null ? null : Instant.ofEpochSecond(lastTime.longValue()).toEpochMilli();
        var quote = new Quote(lastPrice, number(meta, "regularMarketChangePercent"), lastTradeTime, currency);

        var candles = new TreeMap<Long, UpstoxMarketData.Candle>();
        var times = payload.getAsJsonArray("timestamp");
        if (times != null && !times.isEmpty()) {
            var rows = payload.getAsJsonObject("indicators").getAsJsonArray("quote").get(0).getAsJsonObject();
            for (int i = 0; i < times.size(); i++) {
                BigDecimal open = number(rows.getAsJsonArray("open"), i);
                BigDecimal high = number(rows.getAsJsonArray("high"), i);
                BigDecimal low = number(rows.getAsJsonArray("low"), i);
                BigDecimal close = number(rows.getAsJsonArray("close"), i);
                if (times.get(i).isJsonNull() || open == null || high == null || low == null || close == null) continue;
                long timestamp = Instant.ofEpochSecond(times.get(i).getAsLong()).toEpochMilli();
                candles.put(timestamp, new UpstoxMarketData.Candle(timestamp, open, high, low, close));
            }
        }
        String sessionDate = candles.isEmpty() ? null
                : Instant.ofEpochMilli(candles.lastKey()).atZone(indian ? UpstoxMarketData.INDIA : NEW_YORK)
                        .toLocalDate().toString();
        var chart = new Chart(List.copyOf(candles.values()), sessionDate, quote);
        if (!charts.containsKey(request) && charts.size() >= 96) charts.pollFirstEntry();
        charts.put(request, new CachedChart(chart, System.nanoTime()));
        return chart;
    }

    private JsonObject fetch(String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(api.resolve(path)).timeout(TIMEOUT)
                .header("Accept", "application/json").header("User-Agent", "Exchavion/0.1").GET().build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IOException("Could not reach Yahoo Finance.", ex);
        }
        switch (response.statusCode()) {
            case 200 -> { return JsonParser.parseString(response.body()).getAsJsonObject(); }
            case 404 -> throw new IOException("Yahoo Finance has no data for this stock.");
            case 429 -> throw new IOException("Yahoo Finance rate limit reached. Wait before trying again.");
            default -> throw new IOException("Yahoo Finance request failed (HTTP " + response.statusCode() + ").");
        }
    }

    private static boolean indianTicker(String key) {
        return key.matches("[A-Za-z0-9&+_-]{1,32}\\.(NS|BO)");
    }

    private static boolean supportedTicker(String key) {
        return indianTicker(key) || key.matches("[A-Z0-9][A-Z0-9-]{0,19}");
    }

    private static String exchange(String key, String yahooExchange) {
        if (indianTicker(key)) return key.endsWith(".NS") ? "NSE" : "BSE";
        return US_EXCHANGES.get(yahooExchange);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String string(JsonObject object, String key) {
        var value = object.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static BigDecimal number(JsonObject object, String key) {
        var value = object.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsBigDecimal();
    }

    private static BigDecimal number(JsonArray values, int index) {
        if (values == null || index >= values.size() || values.get(index).isJsonNull()) return null;
        return values.get(index).getAsBigDecimal();
    }
}
