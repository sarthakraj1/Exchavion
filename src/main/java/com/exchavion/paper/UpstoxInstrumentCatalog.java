package com.exchavion.paper;

import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.regex.Pattern;

final class UpstoxInstrumentCatalog {
    record Page(List<UpstoxMarketData.Instrument> instruments, int total, int offset, int pageSize) {}
    private record ExchangeListings(LocalDate date, Map<String, UpstoxMarketData.Instrument> instruments) {}

    private static final int PAGE_SIZE = 50;
    // ISIN security types 01 and 02 identify equity shares in the exchange files.
    private static final Pattern EQUITY_KEY = Pattern.compile("(NSE|BSE)_EQ\\|IN[E9][A-Z0-9]{4}0[12][A-Z0-9]{2}[0-9]");
    private final HttpClient http;
    private final URI uri;
    private final Clock clock;
    private final Map<String, ExchangeListings> listings = new HashMap<>();

    UpstoxInstrumentCatalog(HttpClient http, URI uri, Clock clock) {
        this.http = http;
        this.uri = uri;
        this.clock = clock;
    }

    Page browse(String exchange, String term, int offset) throws IOException, InterruptedException {
        String query = term.strip().toUpperCase(Locale.ROOT);
        if (!List.of("ALL", "NSE", "BSE").contains(exchange) || query.length() > 50 || offset < 0) {
            throw new IllegalArgumentException("Choose NSE, BSE, or both and enter a valid search");
        }
        var matches = new ArrayList<UpstoxMarketData.Instrument>();
        for (String market : exchange.equals("ALL") ? List.of("NSE", "BSE") : List.of(exchange)) {
            load(market).values().stream().filter(item -> item.symbol().toUpperCase(Locale.ROOT).contains(query)
                    || item.name().toUpperCase(Locale.ROOT).contains(query)).forEach(matches::add);
        }
        matches.sort(Comparator.comparing((UpstoxMarketData.Instrument item) -> !item.symbol().equalsIgnoreCase(query))
                .thenComparing(UpstoxMarketData.Instrument::symbol).thenComparing(UpstoxMarketData.Instrument::exchange));
        int start = Math.min(offset, matches.size());
        return new Page(List.copyOf(matches.subList(start, Math.min(start + PAGE_SIZE, matches.size()))),
                matches.size(), start, PAGE_SIZE);
    }

    boolean contains(String key) {
        return instrument(key) != null;
    }

    UpstoxMarketData.Instrument instrument(String key) {
        var exchange = listings.get(key.substring(0, Math.max(0, key.indexOf('_'))));
        return exchange == null ? null : exchange.instruments().get(key);
    }

    private Map<String, UpstoxMarketData.Instrument> load(String exchange) throws IOException, InterruptedException {
        LocalDate today = LocalDate.now(clock);
        var cached = listings.get(exchange);
        if (cached != null && cached.date().equals(today)) return cached.instruments();

        var request = HttpRequest.newBuilder(uri.resolve(exchange + ".json.gz"))
                .timeout(Duration.ofSeconds(10)).GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("Upstox " + exchange + " stock list is unavailable.");

        var instruments = new TreeMap<String, UpstoxMarketData.Instrument>();
        try (var json = new InputStreamReader(new GZIPInputStream(new ByteArrayInputStream(response.body())),
                StandardCharsets.UTF_8)) {
            for (var element : JsonParser.parseReader(json).getAsJsonArray()) {
                var row = element.getAsJsonObject();
                String key = UpstoxMarketData.text(row, "instrument_key");
                String symbol = UpstoxMarketData.text(row, "trading_symbol");
                if (key.startsWith(exchange + "_EQ|") && EQUITY_KEY.matcher(key).matches() && !symbol.isBlank()) {
                    instruments.put(key, new UpstoxMarketData.Instrument(key, exchange, symbol,
                            UpstoxMarketData.text(row, "name")));
                }
            }
        }
        if (instruments.isEmpty()) throw new IOException("Upstox returned an empty " + exchange + " stock list.");
        var snapshot = Map.copyOf(instruments);
        listings.put(exchange, new ExchangeListings(today, snapshot));
        return snapshot;
    }
}
