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
    private final Map<String, String> assets;
    private final UpstoxMarketData marketData;
    private long nextOrderId = 1;

    private PaperDashboard(String analyticsToken) throws IOException {
        template = resource("dashboard.html");
        marketPage = resource("market.html");
        assets = Map.of(
                "/dashboard.css", resource("dashboard.css"),
                "/dashboard.js", resource("dashboard.js"),
                "/price-chart.js", resource("price-chart.js"),
                "/market.js", resource("market.js"));
        marketData = analyticsToken == null || analyticsToken.isBlank()
                ? null : new UpstoxMarketData(analyticsToken.strip());
        seed("ABC", "101.25", "101.00", "100.75", "101.50", "101.75", "102.00");
        seed("XYZ", "48.25", "48.00", "47.75", "48.50", "48.75", "49.00");
    }

    public static void main(String[] args) throws IOException {
        int port = args.length == 0 ? 8080 : Integer.parseInt(args[0]);
        HttpServer server = start(port, System.getenv("UPSTOX_ANALYTICS_TOKEN"));
        System.out.println("Exchavion Paper Trading is open at http://127.0.0.1:" + server.getAddress().getPort());
    }

    static HttpServer start(int port) throws IOException {
        return start(port, null);
    }

    private static HttpServer start(int port, String analyticsToken) throws IOException {
        PaperDashboard dashboard = new PaperDashboard(analyticsToken);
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
                case "/" -> {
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
                    render(exchange, 200, selected(query.get("symbol")), query.getOrDefault("notice", ""), false, Map.of());
                }
                case "/dashboard.css", "/dashboard.js", "/price-chart.js", "/market.js" -> {
                    if (method.equals("GET")) {
                        send(exchange, 200, path.endsWith(".css") ? "text/css" : "text/javascript", assets.get(path));
                    } else {
                        methodNotAllowed(exchange, "GET");
                    }
                }
                case "/market" -> {
                    if (method.equals("GET")) {
                        send(exchange, 200, "text/html", marketPage.replace("{{configured}}", Boolean.toString(marketData != null)));
                    } else {
                        methodNotAllowed(exchange, "GET");
                    }
                }
                case "/market/instruments", "/market/chart", "/market/quote" -> marketRequest(exchange, method, path);
                case "/orders", "/cancel" -> {
                    if (method.equals("POST")) {
                        changeOrder(exchange, path);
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
        if (marketData == null) {
            sendJson(exchange, 503, Map.of("error", "Set UPSTOX_ANALYTICS_TOKEN and restart the dashboard."));
            return;
        }
        try {
            Map<String, String> query = fields(exchange.getRequestURI().getRawQuery());
            String key = query.getOrDefault("key", "");
            Object response = switch (path) {
                case "/market/instruments" -> marketData.search(query.getOrDefault("q", ""));
                case "/market/chart" -> marketData.chart(key, query.getOrDefault("range", "1D"));
                case "/market/quote" -> marketData.quote(key);
                default -> throw new IllegalArgumentException("Unknown market data request");
            };
            sendJson(exchange, 200, response);
        } catch (IllegalArgumentException ex) {
            sendJson(exchange, 400, Map.of("error", "Invalid market data request. Select a listed instrument and chart range."));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            sendJson(exchange, 503, Map.of("error", "Upstox request interrupted."));
        } catch (IOException ex) {
            sendJson(exchange, 502, Map.of("error", ex.getMessage() == null ? "Upstox data unavailable." : ex.getMessage()));
        } catch (RuntimeException ex) {
            sendJson(exchange, 502, Map.of("error", "Upstox returned an unreadable market data response."));
        }
    }

    private static void sendJson(HttpExchange exchange, int status, Object result) throws IOException {
        send(exchange, status, "application/json", new Gson().toJson(result));
    }

    private void changeOrder(HttpExchange exchange, String path) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")) {
            send(exchange, 415, "text/plain", "Submit the dashboard form");
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(FORM_LIMIT + 1);
        if (body.length > FORM_LIMIT) {
            send(exchange, 413, "text/plain", "Form is too large");
            return;
        }
        Map<String, String> form;
        try {
            form = fields(new String(body, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException ex) {
            send(exchange, 400, "text/plain", "Invalid form");
            return;
        }
        if (!token.equals(form.get("token"))) {
            send(exchange, 403, "text/plain", "Reload the dashboard and try again");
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
                notice = submit(form, symbol);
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
        exchange.getResponseHeaders().set("Location", "/?symbol=" + selected + "&notice="
                + URLEncoder.encode(notice, StandardCharsets.UTF_8));
        exchange.sendResponseHeaders(303, -1);
    }

    private String submit(Map<String, String> form, String symbol) {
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
        BigDecimal price = type == OrderType.LIMIT ? limitPrice(form.getOrDefault("price", "").strip()) : null;
        Order order = new Order("P-" + nextOrderId, TRADER, symbol, side, type, price, shares, Instant.now());
        List<Trade> fills = trading.submit(order);
        nextOrderId++;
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

    private static BigDecimal limitPrice(String price) {
        if (!price.matches("[0-9]{1,12}(\\.[0-9]{1,2})?") || new BigDecimal(price).signum() <= 0) {
            throw new IllegalArgumentException("Enter a positive limit price with up to two decimal places");
        }
        return new BigDecimal(price);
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
