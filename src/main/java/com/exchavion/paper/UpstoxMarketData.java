package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.Trade;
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
    record Chart(List<Candle> candles, String interval, String sessionDate, boolean yahooFallback) {}
    private record ChartRequest(String key, String range) {}
    private record CachedChart(Chart chart, long expiresAt) {}

    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final URI API = URI.create("https://api.upstox.com/");
    private static final URI INSTRUMENT_CATALOG = URI.create("https://assets.upstox.com/market-quote/instruments/exchange/");
    private static final Duration TIMEOUT = Duration.ofSeconds(8);

    private final String token;
    private final URI api;
    private final Clock clock;
    private final UpstoxInstrumentCatalog catalog;
    private final YahooMarketData chartFallback;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final UpstoxQuoteStream stream;
    private final LinkedHashMap<String, Instrument> instruments = new LinkedHashMap<>();
    private final LinkedHashMap<ChartRequest, CachedChart> charts = new LinkedHashMap<>();

    UpstoxMarketData(String token) {
        this(token, API, Clock.system(INDIA));
    }

    UpstoxMarketData(String token, URI api, Clock clock) {
        this(token, api, clock, INSTRUMENT_CATALOG, new YahooMarketData());
    }

    UpstoxMarketData(String token, URI api, Clock clock, URI catalogUri, YahooMarketData chartFallback) {
        this(token, api, clock, catalogUri, chartFallback, null);
    }

    UpstoxMarketData(String token, URI api, Clock clock, URI catalogUri, YahooMarketData chartFallback,
                     UpstoxQuoteStream stream) {
        this.token = token;
        this.api = api;
        this.clock = clock;
        catalog = new UpstoxInstrumentCatalog(http, catalogUri, clock);
        this.chartFallback = chartFallback;
        this.stream = stream == null ? new UpstoxQuoteStream(http, this::authorizeStream, clock) : stream;
    }

    UpstoxInstrumentCatalog.Page browse(String exchange, String term, int offset) throws IOException, InterruptedException {
        return catalog.browse(exchange, term, offset);
    }

    Map<String, BigDecimal> lastPrices(List<String> keys) throws IOException, InterruptedException {
        if (keys.isEmpty() || keys.size() > 50) throw new IllegalArgumentException("Choose up to 50 stocks");
        keys.forEach(this::requireInstrument);
        String encoded = URLEncoder.encode(String.join(",", keys), StandardCharsets.UTF_8);
        var prices = new LinkedHashMap<String, BigDecimal>();
        for (var entry : data("market-quote/ltp?instrument_key=" + encoded).entrySet()) {
            var row = entry.getValue().getAsJsonObject();
            String key = text(row, "instrument_token");
            if (keys.contains(key) && !text(row, "last_price").isBlank()) {
                BigDecimal price = row.get("last_price").getAsBigDecimal();
                if (price.signum() > 0) prices.put(key, price);
            }
        }
        return prices;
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

    List<Trade> submitPaperOrder(Order order) {
        requireInstrument(order.getSymbol());
        return stream.submitPaperOrder(order);
    }

    boolean cancelPaperOrder(String key, String orderId) {
        // An open order can still be cancelled after the listing leaves a refreshed catalog.
        return stream.cancelPaperOrder(key, orderId);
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
        if (!range.equals("1D") || candles.isEmpty() || !sessionDate(candles.lastKey()).equals(today)) {
            LocalDate from = range.equals("1M") ? today.minusMonths(1) : today.minusDays(7);
            readCandles(data("historical-candle/" + encoded + "/" + interval + "/" + today + "/" + from), candles);
        }
        boolean yahooFallback = fillMissingSessions(key, encoded, range, today, candles);
        LocalDate latestSession = candles.isEmpty() ? null : sessionDate(candles.lastKey());
        if (range.equals("1D") && latestSession != null) {
            candles.values().removeIf(candle -> !sessionDate(candle.timestamp()).equals(latestSession));
        }
        var result = new Chart(List.copyOf(candles.values()), interval,
                latestSession == null ? null : latestSession.toString(), yahooFallback);
        if (charts.size() >= 96) {
            charts.pollFirstEntry();
        }
        charts.put(request, new CachedChart(result, System.nanoTime() + Duration.ofSeconds(45).toNanos()));
        return result;
    }

    private boolean fillMissingSessions(String key, String encoded, String range, LocalDate today,
                                        TreeMap<Long, Candle> candles) throws InterruptedException {
        LocalDate latestCandle = candles.isEmpty() ? LocalDate.MIN : sessionDate(candles.lastKey());
        if (!latestCandle.isBefore(today)) return false;
        try {
            Candle daily = latestDailyCandle(key, encoded);
            if (daily == null) return false;
            LocalDate latestTradeSession = sessionDate(daily.timestamp());
            if (!latestTradeSession.isAfter(latestCandle) || latestTradeSession.isAfter(today)) return false;
            if (range.equals("1M")) {
                candles.putIfAbsent(daily.timestamp(), daily);
                return false;
            }

            Instrument instrument = instruments.get(key);
            if (instrument == null) instrument = catalog.instrument(key);
            String yahooKey = instrument.symbol() + (instrument.exchange().equals("NSE") ? ".NS" : ".BO");
            var supplemental = range.equals("1D") ? chartFallback.recentIntraday(yahooKey)
                    : chartFallback.chart(yahooKey, range);
            boolean added = false;
            for (Candle candle : supplemental.candles()) {
                LocalDate date = sessionDate(candle.timestamp());
                if (date.isAfter(latestCandle) && !date.isAfter(latestTradeSession)) {
                    candles.put(candle.timestamp(), candle);
                    added = true;
                }
            }
            return added;
        } catch (IOException | IllegalArgumentException | com.google.gson.JsonParseException ex) {
            // Keep confirmed Upstox candles if a supplemental source is unavailable.
            return false;
        }
    }

    private Candle latestDailyCandle(String key, String encoded) throws IOException, InterruptedException {
        var quotes = data("market-quote/ohlc?instrument_key=" + encoded + "&interval=1d");
        for (var entry : quotes.entrySet()) {
            var quote = entry.getValue().getAsJsonObject();
            if (!key.equals(text(quote, "instrument_token")) || !quote.has("live_ohlc") || quote.get("live_ohlc").isJsonNull()) {
                continue;
            }
            var row = quote.getAsJsonObject("live_ohlc");
            long timestamp = row.get("ts").getAsLong();
            if (timestamp <= 0) return null;
            return new Candle(sessionDate(timestamp).atStartOfDay(INDIA).toInstant().toEpochMilli(),
                    row.get("open").getAsBigDecimal(), row.get("high").getAsBigDecimal(),
                    row.get("low").getAsBigDecimal(), row.get("close").getAsBigDecimal());
        }
        return null;
    }

    private static LocalDate sessionDate(long timestamp) {
        return Instant.ofEpochMilli(timestamp).atZone(INDIA).toLocalDate();
    }

    private void requireInstrument(String key) {
        if (!instruments.containsKey(key) && !catalog.contains(key)) {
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

    static String text(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }
}
