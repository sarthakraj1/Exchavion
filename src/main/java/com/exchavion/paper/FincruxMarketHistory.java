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
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Temporary historical data source for the market chart. */
final class FincruxMarketHistory {
    record Company(String key, String symbol, String name) {}
    record Candle(long timestamp, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {}
    record Chart(List<Candle> candles) {}

    private static final URI API = URI.create("https://api.fincrux.org/");
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final URI api;
    private final Clock clock;
    private final String encodedKey;
    private final LinkedHashMap<String, Chart> charts = new LinkedHashMap<>();
    private Map<String, Company> companies = Map.of();
    private LocalDate catalogDay;
    private LocalDate chartDay;

    FincruxMarketHistory(String apiKey) {
        this(apiKey, API, Clock.system(UpstoxMarketData.INDIA));
    }

    FincruxMarketHistory(String apiKey, URI api, Clock clock) {
        this.api = api;
        this.clock = clock;
        encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
    }

    List<Company> search(String term) throws IOException, InterruptedException {
        String query = term.strip().toUpperCase(Locale.ROOT);
        if (query.isEmpty() || query.length() > 50) {
            throw new IllegalArgumentException("Enter a company name or ticker up to 50 characters");
        }
        LocalDate today = LocalDate.now(clock);
        if (!today.equals(catalogDay)) {
            var updated = new HashMap<String, Company>();
            for (var entry : data("api/all_companies", "")) {
                JsonObject company = entry.getAsJsonObject();
                String symbol = company.get("trading_symbol").getAsString();
                if (!symbol.isBlank()) {
                    updated.putIfAbsent(symbol, new Company(symbol, symbol, company.get("name").getAsString()));
                }
            }
            companies = Map.copyOf(updated);
            catalogDay = today;
        }
        return companies.values().stream()
                .filter(item -> item.symbol().toUpperCase(Locale.ROOT).contains(query)
                        || item.name().toUpperCase(Locale.ROOT).contains(query))
                .sorted(Comparator.comparing((Company item) -> !item.symbol().equalsIgnoreCase(query))
                        .thenComparing(Company::symbol))
                .limit(25)
                .toList();
    }

    Chart chart(String symbol) throws IOException, InterruptedException {
        if (!companies.containsKey(symbol)) {
            throw new IllegalArgumentException("Select a stock from the search results");
        }
        LocalDate today = LocalDate.now(clock);
        if (!today.equals(chartDay)) {
            charts.clear();
            chartDay = today;
        }
        Chart cached = charts.get(symbol);
        if (cached != null) {
            return cached;
        }

        LocalDate end = today.minusDays(1);
        LocalDate start = end.minusDays(45);
        var candles = new TreeMap<LocalDate, Candle>();
        String encodedSymbol = URLEncoder.encode(symbol, StandardCharsets.UTF_8).replace("+", "%20");
        for (var entry : data("api/historicals/" + encodedSymbol,
                "interval=day&from_date=" + start + "&to_date=" + end + "&")) {
            JsonObject row = entry.getAsJsonObject();
            LocalDate date = LocalDate.parse(row.get("time").getAsString());
            if (date.isBefore(start) || date.isAfter(end)) {
                continue;
            }
            long timestamp = date.atStartOfDay(UpstoxMarketData.INDIA).toInstant().toEpochMilli();
            candles.put(date, new Candle(timestamp, row.get("open").getAsBigDecimal(),
                    row.get("high").getAsBigDecimal(), row.get("low").getAsBigDecimal(), row.get("close").getAsBigDecimal()));
        }
        var chart = new Chart(List.copyOf(candles.values()));
        if (charts.size() >= 64) {
            charts.pollFirstEntry();
        }
        charts.put(symbol, chart);
        return chart;
    }

    private JsonArray data(String path, String query) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(api.resolve(path + "?" + query + "api_key=" + encodedKey))
                .timeout(TIMEOUT).header("Accept", "application/json").GET().build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IOException("Could not reach Fincrux.");
        }
        switch (response.statusCode()) {
            case 200 -> { }
            case 401, 403 -> throw new IOException("Fincrux rejected the request. Check your API key.");
            case 429 -> throw new IOException("Fincrux request limit reached. Existing charts are still cached.");
            default -> throw new IOException("Fincrux market data request failed (HTTP " + response.statusCode() + ").");
        }
        JsonObject result = JsonParser.parseString(response.body()).getAsJsonObject();
        if (!result.has("success") || !result.get("success").getAsBoolean() || !result.has("data")) {
            throw new IOException("Fincrux returned no market data.");
        }
        return result.getAsJsonArray("data");
    }
}
