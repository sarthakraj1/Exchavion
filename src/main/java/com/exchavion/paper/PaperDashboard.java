package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderType;
import com.exchavion.model.PaperAccount;
import com.exchavion.model.Trade;
import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Local, in-memory paper trading demo served by the JDK HTTP server. */
public final class PaperDashboard {
    private static final List<String> SYMBOLS = List.of("ABC", "XYZ");
    private static final String TRADER = "demo";
    private static final String MAKER = "demo-liquidity";
    private static final String SAMPLE_PATH = "/sample-quotes";
    private static final int FORM_LIMIT = 4096;
    private static final PaperAccount OPENING_ACCOUNT =
            new PaperAccount(new BigDecimal("25000.00"), Map.of("ABC", 40L, "XYZ", 25L));
    private static final Map<String, BigDecimal> OPENING_COSTS =
            Map.of("ABC", new BigDecimal("100.00"), "XYZ", new BigDecimal("50.00"));
    private static final Map<String, BigDecimal> DEMO_PRICES =
            Map.of("ABC", new BigDecimal("101.38"), "XYZ", new BigDecimal("48.38"));

    private final PaperTrading trading = PaperTrading.forSymbols(Set.copyOf(SYMBOLS), Map.of(
            TRADER, OPENING_ACCOUNT,
            MAKER, new PaperAccount(new BigDecimal("100000.00"), Map.of("ABC", 200L, "XYZ", 200L))));
    private final String token = UUID.randomUUID().toString();
    private final String template;
    private final String marketPage;
    private final SampleQuoteView sampleView;
    private final QuotedPaperTrading sampleTrading;
    private final InstantSource sampleClock;
    private final Map<String, String> assets;
    private final UpstoxMarketData marketData;
    private final FincruxMarketHistory marketHistory;
    private final YahooMarketData yahooData;
    private long nextOrderId = 1;
    private long nextSampleOrderId = 1;
    private long nextUpstoxPaperOrderId = 1;

    private PaperDashboard(UpstoxMarketData marketData, FincruxMarketHistory marketHistory, YahooMarketData yahooData,
                           InstantSource sampleClock) throws IOException {
        template = resource("dashboard.html");
        marketPage = resource("market.html");
        this.sampleClock = sampleClock;
        sampleTrading = new QuotedPaperTrading(TRADER,
                new PaperAccount(new BigDecimal("25000.00"), Map.of("ABC", 20L, "XYZ", 10L)), sampleClock);
        sampleView = new SampleQuoteView(sampleTrading, SYMBOLS, token, resource("sample-quotes.html"));
        sampleTrading.updateQuote(new QuotedPaperTrading.Quote("ABC", sampleClock.instant(),
                new QuotedPaperTrading.Level(new BigDecimal("99.00"), 6),
                new QuotedPaperTrading.Level(new BigDecimal("100.00"), 6)));
        sampleTrading.updateQuote(new QuotedPaperTrading.Quote("XYZ", sampleClock.instant(),
                new QuotedPaperTrading.Level(new BigDecimal("49.00"), 6),
                new QuotedPaperTrading.Level(new BigDecimal("50.00"), 6)));
        assets = Map.of(
                "/dashboard.css", resource("dashboard.css"),
                "/dashboard.js", resource("dashboard.js"),
                "/price-chart.js", resource("price-chart.js"),
                "/market.js", resource("market.js"),
                "/sample-quotes.js", resource("sample-quotes.js"));
        this.marketData = marketData;
        this.marketHistory = marketHistory;
        this.yahooData = yahooData;
        seed("ABC", "101.25", "101.00", "100.75", "101.50", "101.75", "102.00");
        seed("XYZ", "48.25", "48.00", "47.75", "48.50", "48.75", "49.00");
    }

    public static void main(String[] args) throws IOException {
        int port = args.length == 0 ? 8080 : Integer.parseInt(args[0]);
        String analyticsToken = System.getenv("UPSTOX_ANALYTICS_TOKEN");
        String fincruxKey = System.getenv("FINCRUX_API_KEY");
        UpstoxMarketData live = analyticsToken == null || analyticsToken.isBlank()
                ? null : new UpstoxMarketData(analyticsToken.strip());
        FincruxMarketHistory history = live != null || fincruxKey == null || fincruxKey.isBlank()
                ? null : new FincruxMarketHistory(fincruxKey.strip());
        YahooMarketData yahoo = live == null && history == null ? new YahooMarketData() : null;
        HttpServer server = start(port, live, history, yahoo, InstantSource.system());
        System.out.println("Exchavion Paper Trading is open at http://127.0.0.1:" + server.getAddress().getPort());
    }

    static HttpServer start(int port) throws IOException {
        return start(port, null, null);
    }

    static HttpServer start(int port, UpstoxMarketData live, FincruxMarketHistory history) throws IOException {
        return start(port, live, history, InstantSource.system());
    }

    static HttpServer start(int port, UpstoxMarketData live, FincruxMarketHistory history, InstantSource sampleClock)
            throws IOException {
        return start(port, live, history, null, sampleClock);
    }

    static HttpServer start(int port, UpstoxMarketData live, FincruxMarketHistory history, YahooMarketData yahoo,
                            InstantSource sampleClock) throws IOException {
        PaperDashboard dashboard = new PaperDashboard(live, history, yahoo, sampleClock);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        // The JDK's default executor handles the demo ledger on one thread.
        server.createContext("/", dashboard::handle);
        server.start();
        return server;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String host = exchange.getRequestHeaders().getFirst("Host");
            String authority = "127.0.0.1:" + exchange.getLocalAddress().getPort();
            if (!authority.equals(host)) {
                send(exchange, 403, "text/plain", "Open the dashboard from " + authority);
                return;
            }
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'none'; style-src 'self'; script-src 'self'; connect-src 'self'; form-action 'self'; frame-ancestors 'none'");
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            switch (path) {
                case "/", SAMPLE_PATH -> {
                    if (!method.equals("GET")) {
                        methodNotAllowed(exchange, "GET");
                        return;
                    }
                    Map<String, String> query;
                    try {
                        query = fields(exchange.getRequestURI().getRawQuery());
                    } catch (IllegalArgumentException ex) {
                        send(exchange, 400, "text/plain", "Invalid query");
                        return;
                    }
                    String notice = query.getOrDefault("notice", "");
                    if (path.equals(SAMPLE_PATH)) {
                        send(exchange, 200, "text/html",
                                sampleView.render(selected(query.get("symbol")), notice, false, Map.of(), Map.of()));
                    } else {
                        render(exchange, 200, selected(query.get("symbol")), notice, false, Map.of());
                    }
                }
                case "/dashboard.css", "/dashboard.js", "/price-chart.js", "/market.js", "/sample-quotes.js" -> {
                    if (method.equals("GET")) {
                        send(exchange, 200, path.endsWith(".css") ? "text/css" : "text/javascript", assets.get(path));
                    } else {
                        methodNotAllowed(exchange, "GET");
                    }
                }
                case "/market" -> {
                    if (method.equals("GET")) {
                        String mode = marketData != null ? "upstox" : marketHistory != null ? "fincrux"
                                : yahooData != null ? "yahoo" : "unconfigured";
                        String title = mode.equals("yahoo") ? "NSE, BSE &amp; U.S. Market Data" : "NSE &amp; BSE Market Data";
                        send(exchange, 200, "text/html", marketPage.replace("{{mode}}", mode)
                                .replace("{{marketTitle}}", title)
                                .replace("{{paperToken}}", marketData == null ? "" : token));
                    } else {
                        methodNotAllowed(exchange, "GET");
                    }
                }
                case "/market/instruments", "/market/catalog", "/market/prices", "/market/chart", "/market/quote" ->
                        marketRequest(exchange, method, path);
                case "/market/paper/orders", "/market/paper/cancel" -> {
                    if (method.equals("POST")) {
                        changeUpstoxPaperOrder(exchange, path);
                    } else {
                        methodNotAllowed(exchange, "POST");
                    }
                }
                case "/orders", "/cancel" -> {
                    if (method.equals("POST")) {
                        changeOrder(exchange, path);
                    } else {
                        methodNotAllowed(exchange, "POST");
                    }
                }
                case "/sample-quotes/orders", "/sample-quotes/publish", "/sample-quotes/cancel",
                        "/sample-quotes/state" -> {
                    if (method.equals("POST")) {
                        changeSample(exchange, path);
                    } else {
                        methodNotAllowed(exchange, "POST");
                    }
                }
                default -> send(exchange, 404, "text/plain", "Page not found");
            }
        }
    }

    private void marketRequest(HttpExchange exchange, String method, String path) throws IOException {
        if (!method.equals("GET")) {
            methodNotAllowed(exchange, "GET");
            return;
        }
        if (marketData == null && marketHistory == null && yahooData == null) {
            sendJson(exchange, 503, Map.of("error", "Market data is unavailable."));
            return;
        }
        if (marketHistory != null && path.equals("/market/quote")) {
            sendJson(exchange, 404, Map.of("error", "Fincrux mode provides historical candles."));
            return;
        }
        if (marketData == null && (path.equals("/market/catalog") || path.equals("/market/prices"))) {
            sendJson(exchange, 404, Map.of("error", "The exchange stock browser requires Upstox."));
            return;
        }
        try {
            Map<String, String> query = fields(exchange.getRequestURI().getRawQuery());
            String key = query.getOrDefault("key", "");
            String term = query.getOrDefault("q", "");
            String range = query.getOrDefault("range", "1D");
            Object response = switch (path) {
                case "/market/catalog" -> marketData.browse(query.getOrDefault("exchange", "ALL"), term,
                        Integer.parseInt(query.getOrDefault("offset", "0")));
                case "/market/prices" -> marketData.lastPrices(List.of(query.getOrDefault("keys", "").split(",", -1)));
                case "/market/instruments" -> marketData != null ? marketData.search(term)
                        : marketHistory != null ? marketHistory.search(term) : yahooData.search(term);
                case "/market/chart" -> marketData != null ? marketData.chart(key, range)
                        : marketHistory != null ? marketHistory.chart(key) : yahooData.chart(key, range);
                case "/market/quote" -> marketData != null ? marketData.quote(key) : yahooData.chart(key, "1D").quote();
                default -> throw new IllegalArgumentException("Unknown market data request");
            };
            sendJson(exchange, 200, response);
        } catch (IllegalArgumentException ex) {
            sendJson(exchange, 400, Map.of("error", "Invalid market data request. Select a listed instrument and chart range."));
        } catch (IllegalStateException ex) {
            sendJson(exchange, 422, Map.of("error", ex.getMessage()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            sendJson(exchange, 503, Map.of("error", "Market data request interrupted."));
        } catch (IOException ex) {
            sendJson(exchange, 502, Map.of("error", ex.getMessage() == null ? "Market data unavailable." : ex.getMessage()));
        } catch (RuntimeException ex) {
            sendJson(exchange, 502, Map.of("error", "The provider returned an unreadable market data response."));
        }
    }

    private static void sendJson(HttpExchange exchange, int status, Object result) throws IOException {
        send(exchange, status, "application/json", new Gson().toJson(result));
    }

    private Map<String, String> readForm(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")) {
            send(exchange, 415, "text/plain", "Submit the dashboard form");
            return null;
        }
        byte[] body = exchange.getRequestBody().readNBytes(FORM_LIMIT + 1);
        if (body.length > FORM_LIMIT) {
            send(exchange, 413, "text/plain", "Form is too large");
            return null;
        }
        Map<String, String> form;
        try {
            form = fields(new String(body, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException ex) {
            send(exchange, 400, "text/plain", "Invalid form");
            return null;
        }
        if (!token.equals(form.get("token"))) {
            send(exchange, 403, "text/plain", "Reload the dashboard and try again");
            return null;
        }
        return form;
    }

    private void changeOrder(HttpExchange exchange, String path) throws IOException {
        Map<String, String> form = readForm(exchange);
        if (form == null) {
            return;
        }
        String selected = selected(form.get("view"));
        String notice;
        try {
            String symbol = form.getOrDefault("symbol", "");
            if (!SYMBOLS.contains(symbol)) {
                throw new IllegalArgumentException("Choose a demo symbol");
            }
            if (path.equals("/orders")) {
                Order order = parseOrder(form, "P-" + nextOrderId, symbol);
                List<Trade> fills = trading.submit(order);
                nextOrderId++;
                notice = orderNotice(order, fills);
                selected = symbol;
            } else {
                String id = form.get("id");
                boolean owned = trading.openOrders(TRADER).stream()
                        .anyMatch(order -> order.symbol().equals(symbol) && order.id().equals(id));
                if (!owned || !trading.cancel(symbol, id)) {
                    throw new IllegalStateException("That order is no longer open");
                }
                notice = "Order " + id + " cancelled.";
            }
        } catch (IllegalArgumentException | IllegalStateException ex) {
            render(exchange, 422, selected, ex.getMessage(), true, path.equals("/orders") ? form : Map.of());
            return;
        }
        redirect(exchange, "/?symbol=" + selected + "&notice=", notice);
    }

    private void changeUpstoxPaperOrder(HttpExchange exchange, String path) throws IOException {
        if (marketData == null) {
            sendJson(exchange, 404, Map.of("error", "Upstox paper orders require a configured market feed."));
            return;
        }
        Map<String, String> form = readForm(exchange);
        if (form == null) return;
        String key = form.getOrDefault("symbol", "");
        try {
            String notice;
            if (path.endsWith("/orders")) {
                Order order = parseOrder(form, "U-" + nextUpstoxPaperOrderId, key);
                List<Trade> fills = marketData.submitPaperOrder(order);
                nextUpstoxPaperOrderId++;
                notice = orderNotice(order, fills);
            } else {
                String id = form.getOrDefault("id", "");
                if (!marketData.cancelPaperOrder(key, id)) throw new IllegalStateException("That paper order is no longer open.");
                notice = "Paper order " + id + " cancelled.";
            }
            sendJson(exchange, 200, Map.of("notice", notice));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            sendJson(exchange, 422, Map.of("error", ex.getMessage()));
        }
    }

    private void changeSample(HttpExchange exchange, String path) throws IOException {
        Map<String, String> form = readForm(exchange);
        if (form == null) {
            return;
        }
        String requestedSymbol = form.getOrDefault("symbol", SYMBOLS.getFirst());
        String symbol = selected(requestedSymbol);
        String notice;
        try {
            if (!symbol.equals(requestedSymbol)) {
                throw new IllegalArgumentException("Choose a sample stock");
            }
            switch (path) {
                case "/sample-quotes/orders" -> {
                    Order order = parseOrder(form, "Q-" + nextSampleOrderId, symbol);
                    List<Trade> fills = sampleTrading.submit(order);
                    nextSampleOrderId++;
                    notice = orderNotice(order, fills);
                }
                case "/sample-quotes/publish" -> {
                    Instant receivedAt = sampleClock.instant();
                    var status = sampleTrading.quoteStatus(symbol);
                    if (status == QuotedPaperTrading.QuoteStatus.FEED_DISCONNECTED
                            || status == QuotedPaperTrading.QuoteStatus.MARKET_CLOSED) {
                        throw new IllegalStateException(status.description + ". Quotes cannot be published.");
                    }
                    var quote = new QuotedPaperTrading.Quote(symbol, receivedAt,
                            sampleLevel(form, "bid"), sampleLevel(form, "ask"));
                    List<Trade> fills = sampleTrading.updateQuote(quote);
                    if (sampleTrading.quoteDepth(symbol).quote() != quote) {
                        throw new IllegalStateException("Publish a newer quote. Try again.");
                    }
                    notice = fills.isEmpty() ? "Sample quote published."
                            : "Sample quote published. Filled " + fills.size()
                            + (fills.size() == 1 ? " waiting order." : " waiting orders.");
                }
                case "/sample-quotes/cancel" -> {
                    String id = form.get("id");
                    if (!sampleTrading.cancel(symbol, id)) {
                        throw new IllegalStateException("That order is no longer open");
                    }
                    notice = "Order " + id + " cancelled.";
                }
                case "/sample-quotes/state" -> {
                    switch (form.getOrDefault("action", "")) {
                        case "disconnect" -> sampleTrading.setFeedConnected(false);
                        case "reconnect" -> sampleTrading.setFeedConnected(true);
                        case "close" -> sampleTrading.setMarketOpen(symbol, false);
                        case "open" -> sampleTrading.setMarketOpen(symbol, true);
                        default -> throw new IllegalArgumentException("Unknown sample feed or market action");
                    }
                    notice = "";
                }
                default -> throw new IllegalArgumentException("Unknown sample order action");
            }
        } catch (IllegalArgumentException | IllegalStateException ex) {
            Map<String, String> orderForm = path.endsWith("/orders") ? form : Map.of();
            Map<String, String> quoteForm = path.endsWith("/publish") ? form : Map.of();
            send(exchange, 422, "text/html", sampleView.render(symbol, ex.getMessage(), true, orderForm, quoteForm));
            return;
        }
        redirect(exchange, SAMPLE_PATH + "?symbol=" + symbol + "&notice=", notice);
    }

    private static QuotedPaperTrading.Level sampleLevel(Map<String, String> form, String side) {
        long shares;
        try {
            shares = Long.parseLong(form.getOrDefault(side + "Shares", "").strip());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Enter a nonnegative whole-share " + side + " size");
        }
        if (shares < 0) {
            throw new IllegalArgumentException("Enter a nonnegative whole-share " + side + " size");
        }
        return shares == 0 ? null
                : new QuotedPaperTrading.Level(positivePrice(form.getOrDefault(side + "Price", ""), side + " price"), shares);
    }

    private static Order parseOrder(Map<String, String> form, String id, String symbol) {
        String sideInput = form.get("side");
        String typeInput = form.get("type");
        if (!"BUY".equals(sideInput) && !"SELL".equals(sideInput)) {
            throw new IllegalArgumentException("Choose Buy or Sell");
        }
        if (!"LIMIT".equals(typeInput) && !"MARKET".equals(typeInput)) {
            throw new IllegalArgumentException("Choose Limit or Market");
        }
        OrderSide side = OrderSide.valueOf(sideInput);
        OrderType type = OrderType.valueOf(typeInput);
        long shares;
        try {
            shares = Long.parseLong(form.getOrDefault("quantity", "").strip());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Enter a positive whole-share quantity");
        }
        BigDecimal price = type == OrderType.LIMIT ? positivePrice(form.getOrDefault("price", ""), "limit price") : null;
        return new Order(id, TRADER, symbol, side, type, price, shares, Instant.now());
    }

    private static String orderNotice(Order order, List<Trade> fills) {
        return switch (order.getStatus()) {
            case NEW -> "Order " + order.getOrderId() + " is open.";
            case PARTIALLY_FILLED -> "Filled " + order.getFilledQuantity() + " shares. "
                    + order.getRemainingQuantity() + " are still open.";
            case FILLED -> "Filled " + order.getFilledQuantity() + " shares in " + fills.size() + (fills.size() == 1 ? " trade." : " trades.");
            case CANCELLED -> order.getFilledQuantity() == 0
                    ? "No matching orders. Market order cancelled."
                    : "Filled " + order.getFilledQuantity() + " shares. The remaining " + order.getRemainingQuantity() + " were cancelled.";
        };
    }

    private static BigDecimal positivePrice(String input, String label) {
        String price = input.strip();
        if (!price.matches("[0-9]{1,12}(\\.[0-9]{1,2})?") || new BigDecimal(price).signum() <= 0) {
            throw new IllegalArgumentException("Enter a positive " + label + " with up to two decimal places");
        }
        return new BigDecimal(price);
    }

    private static void redirect(HttpExchange exchange, String path, String notice) throws IOException {
        exchange.getResponseHeaders().set("Location", path + URLEncoder.encode(notice, StandardCharsets.UTF_8));
        exchange.sendResponseHeaders(303, -1);
    }

    private void render(HttpExchange exchange, int status, String symbol, String notice, boolean error,
                        Map<String, String> form) throws IOException {
        var view = new DashboardView(trading, SYMBOLS, TRADER, token, template);
        var performance = PaperPerformance.calculate(OPENING_ACCOUNT.positions(), OPENING_COSTS,
                trading.fills(TRADER), DEMO_PRICES);
        send(exchange, status, "text/html", view.render(symbol, notice, error, form, DEMO_PRICES, performance));
    }

    private void seed(String symbol, String bestBid, String secondBid, String thirdBid,
                      String bestAsk, String secondAsk, String thirdAsk) {
        String[] bids = {bestBid, secondBid, thirdBid};
        String[] asks = {bestAsk, secondAsk, thirdAsk};
        for (int i = 0; i < bids.length; i++) {
            trading.submit(seedOrder(symbol, OrderSide.BUY, i, bids[i], 20L + i * 10L));
            trading.submit(seedOrder(symbol, OrderSide.SELL, i, asks[i], 10L + i * 10L));
        }
    }

    private static Order seedOrder(String symbol, OrderSide side, int level, String price, long shares) {
        return new Order("SEED-" + side + "-" + level, MAKER, symbol, side, OrderType.LIMIT,
                new BigDecimal(price), shares, Instant.EPOCH);
    }

    private static String selected(String symbol) {
        return symbol != null && SYMBOLS.contains(symbol) ? symbol : SYMBOLS.getFirst();
    }

    private static Map<String, String> fields(String encoded) {
        Map<String, String> result = new HashMap<>();
        if (encoded != null && !encoded.isEmpty()) {
            for (String pair : encoded.split("&")) {
                String[] field = pair.split("=", 2);
                result.putIfAbsent(URLDecoder.decode(field[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(field.length == 2 ? field[1] : "", StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static void methodNotAllowed(HttpExchange exchange, String allowed) throws IOException {
        exchange.getResponseHeaders().set("Allow", allowed);
        send(exchange, 405, "text/plain", "Method not allowed");
    }

    private static void send(HttpExchange exchange, int status, String contentType, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static String resource(String filename) throws IOException {
        try (var stream = PaperDashboard.class.getResourceAsStream(filename)) {
            if (stream == null) {
                throw new IOException("Missing dashboard resource " + filename);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
