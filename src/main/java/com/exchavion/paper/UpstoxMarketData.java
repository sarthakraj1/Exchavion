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
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.StreamSupport;

final class UpstoxMarketData {
    record Instrument(String key, String exchange, String symbol, String name) {}
    record Candle(long timestamp, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {}
    record Chart(List<Candle> candles, String interval, String sessionDate) {}
    private record ChartRequest(String key, String range) {}
    private record CachedChart(Chart chart, long expiresAt) {}

    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final URI API = URI.create("https://api.upstox.com/");
    private static final Duration TIMEOUT = Duration.ofSeconds(8);

    private final String token;
    private final URI api;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final UpstoxQuoteStream stream = new UpstoxQuoteStream(http, this::authorizeStream);
    private final LinkedHashMap<String, Instrument> instruments = new LinkedHashMap<>();
    private final LinkedHashMap<ChartRequest, CachedChart> charts = new LinkedHashMap<>();

    UpstoxMarketData(String token) {
        this(token, API, Clock.system(INDIA));
    }

    UpstoxMarketData(String token, URI api, Clock clock) {
        this.token = token;
        this.api = api;
        this.clock = clock;
    }

    List<Instrument> search(String term) throws IOException, InterruptedException {
        String query = term.strip();
        if (query.isEmpty() || query.length() > 50) {
            throw new IllegalArgumentException("Enter a company name or ticker up to 50 characters");
        }
        var items = fetch("v2/instruments/search?query=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&exchanges=NSE,BSE&segments=EQ&records=30").getAsJsonArray("data");
        var matches = StreamSupport.stream(items.spliterator(), false)
                .map(element -> element.getAsJsonObject())
                .filter(item -> List.of("NSE_EQ", "BSE_EQ").contains(text(item, "segment")))
                .map(item -> new Instrument(text(item, "instrument_key"), text(item, "exchange"),
                        text(item, "trading_symbol"), text(item, "name")))
                .filter(item -> item.key().matches("(NSE|BSE)_EQ\\|[A-Za-z0-9]+") && !item.symbol().isBlank())
                .sorted(Comparator.comparing((Instrument item) -> !item.symbol().equalsIgnoreCase(query))
                        .thenComparing(Instrument::symbol).thenComparing(Instrument::exchange))
                .toList();
        for (Instrument item : matches) {
            if (instruments.size() >= 4096) instruments.pollFirstEntry();
            instruments.put(item.key(), item);
        }
        return matches;
    }

    UpstoxQuoteStream.Quote quote(String key) throws IOException, InterruptedException {
        requireInstrument(key);
        return stream.quote(key);
    }

    Chart chart(String key, String range) throws IOException, InterruptedException {
        requireInstrument(key);
        String interval = switch (range) {
            case "1D" -> "minutes/15";
            case "1W" -> "hours/1";
            case "1M" -> "days/1";
            default -> throw new IllegalArgumentException("Choose 1D, 1W, or 1M");
        };
        var request = new ChartRequest(key, range);
        var cached = charts.get(request);
        if (cached != null && cached.expiresAt() > System.nanoTime()) {
            return cached.chart();
        }

        LocalDate today = LocalDate.now(clock);
        String encoded = URLEncoder.encode(key, StandardCharsets.UTF_8);
        var candles = new TreeMap<Long, Candle>();
        readCandles(data("historical-candle/intraday/" + encoded + "/" + interval), candles);
        LocalDate chartDay = today;
        if (!range.equals("1D") || candles.isEmpty()) {
            LocalDate until = today.minusDays(1);
            LocalDate from = range.equals("1M") ? today.minusMonths(1) : today.minusDays(7);
            readCandles(data("historical-candle/" + encoded + "/" + interval + "/" + until + "/" + from), candles);
            if (range.equals("1D") && !candles.isEmpty()) {
                chartDay = Instant.ofEpochMilli(candles.lastKey()).atZone(INDIA).toLocalDate();
                LocalDate lastSession = chartDay;
                candles.values().removeIf(candle ->
                        !Instant.ofEpochMilli(candle.timestamp()).atZone(INDIA).toLocalDate().equals(lastSession));
            }
        }
        var result = new Chart(List.copyOf(candles.values()), interval, chartDay.toString());
        if (charts.size() >= 96) {
            charts.pollFirstEntry();
        }
        charts.put(request, new CachedChart(result, System.nanoTime() + Duration.ofSeconds(45).toNanos()));
        return result;
    }

    private void requireInstrument(String key) {
        if (!instruments.containsKey(key)) {
            throw new IllegalArgumentException("Select an NSE or BSE stock from the search results");
        }
    }

    static void readCandles(JsonObject data, Map<Long, Candle> candles) {
        JsonArray rows = data.getAsJsonArray("candles");
        for (var element : rows) {
            var row = element.getAsJsonArray();
            long timestamp = OffsetDateTime.parse(row.get(0).getAsString()).toInstant().toEpochMilli();
            candles.putIfAbsent(timestamp, new Candle(timestamp, row.get(1).getAsBigDecimal(), row.get(2).getAsBigDecimal(),
                    row.get(3).getAsBigDecimal(), row.get(4).getAsBigDecimal()));
        }
    }

    private URI authorizeStream() throws IOException, InterruptedException {
        URI uri = URI.create(text(data("feed/market-data-feed/authorize"), "authorized_redirect_uri"));
        if (!"wss".equals(uri.getScheme()) || uri.getHost() == null || !uri.getHost().endsWith(".upstox.com")) {
            throw new IOException("Upstox returned an invalid feed address");
        }
        return uri;
    }

    private JsonObject data(String path) throws IOException, InterruptedException {
        return fetch("v3/" + path).getAsJsonObject("data");
    }

    private JsonObject fetch(String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(api.resolve(path)).timeout(TIMEOUT)
                .header("Authorization", "Bearer " + token).header("Accept", "application/json").GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        checkStatus(response.statusCode());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        if (!"success".equals(text(envelope, "status")) || !envelope.has("data")) {
            throw new IOException("Upstox returned no market data");
        }
        return envelope;
    }

    private static void checkStatus(int status) throws IOException {
        switch (status) {
            case 200 -> { }
            case 401, 403 -> throw new IOException("Upstox rejected the request. Check your Analytics Token.");
            case 429 -> throw new IOException("Upstox request limit reached. Try again shortly.");
            default -> throw new IOException("Upstox market data request failed (HTTP " + status + ").");
        }
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }
}
