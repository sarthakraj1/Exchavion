package com.exchavion.paper;

import com.exchavion.model.OrderSide;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.exchavion.paper.DashboardView.checked;
import static com.exchavion.paper.DashboardView.escape;
import static com.exchavion.paper.DashboardView.side;

final class SampleQuoteView {
    private static final Locale INDIA = Locale.forLanguageTag("en-IN");
    private final NumberFormat currency = NumberFormat.getCurrencyInstance(INDIA);
    private final NumberFormat integer = NumberFormat.getIntegerInstance(INDIA);
    private final QuotedPaperTrading trading;
    private final List<String> symbols;
    private final String token;
    private final String template;

    SampleQuoteView(QuotedPaperTrading trading, List<String> symbols, String token, String template) {
        this.trading = trading;
        this.symbols = symbols;
        this.token = token;
        this.template = template;
    }

    String render(String symbol, String notice, boolean error, Map<String, String> orderForm, Map<String, String> quoteForm) {
        var account = trading.account();
        var depth = trading.quoteDepth(symbol);
        var status = trading.quoteStatus(symbol);
        boolean connected = trading.feedConnected();
        boolean open = trading.marketOpen(symbol);
        var bid = depth.quote().bid();
        var ask = depth.quote().ask();
        var available = trading.availableCash();
        String message = notice.isBlank() ? "" : """
                <div class="notice %s" role="%s">%s</div>
                """.formatted(error ? "notice-error" : "", error ? "alert" : "status", escape(notice));
        String rows = level("Bid", bid, depth.bidShares()) + level("Ask", ask, depth.askShares());
        return template.formatted(currency.format(account.cash()), currency.format(account.cash().subtract(available)),
                currency.format(available), integer.format(account.shares(symbol)), message, rows, token,
                field(quoteForm, "bidPrice", price(bid)), field(quoteForm, "bidShares", shares(bid)),
                field(quoteForm, "askPrice", price(ask)), field(quoteForm, "askShares", shares(ask)),
                checked(orderForm, "side", "BUY", "BUY"), checked(orderForm, "side", "SELL", "BUY"),
                checked(orderForm, "type", "LIMIT", "LIMIT"), checked(orderForm, "type", "MARKET", "LIMIT"),
                field(orderForm, "quantity", "10"), field(orderForm, "price", price(ask)), openOrders(symbol), fills(symbol),
                depth.timeToExpiry().toMillis(), status.description, status.name(),
                connected ? "disconnect" : "reconnect", connected ? "Disconnect feed" : "Reconnect feed",
                open ? "close" : "open", open ? "Close market" : "Open market", escape(symbol), symbolLinks(symbol));
    }

    private String symbolLinks(String selected) {
        var links = new StringBuilder();
        for (String symbol : symbols) {
            links.append("<a href=\"/sample-quotes?symbol=").append(escape(symbol)).append("\"");
            if (symbol.equals(selected)) links.append(" aria-current=\"page\"");
            links.append(">").append(escape(symbol)).append("</a>");
        }
        return links.toString();
    }

    private String openOrders(String symbol) {
        var orders = trading.openOrders(symbol);
        if (orders.isEmpty()) return "<tr><td colspan=\"5\" class=\"empty\">No open orders</td></tr>";
        var rows = new StringBuilder();
        for (var order : orders) {
            String id = escape(order.id());
            rows.append("""
                    <tr><th scope="row">%s</th><td>%s</td><td>%s</td><td>%s</td>
                    <td><form method="post" action="/sample-quotes/cancel">
                      <input type="hidden" name="token" value="%s">
                      <input type="hidden" name="symbol" value="%s">
                      <input type="hidden" name="id" value="%s">
                      <button class="cancel" aria-label="Cancel order %s">Cancel</button>
                    </form></td></tr>
                    """.formatted(id, side(order.side()), currency.format(order.price()),
                    integer.format(order.remaining()), token, escape(symbol), id, id));
        }
        return rows.toString();
    }

    private String fills(String symbol) {
        var fills = trading.fills().stream().filter(fill -> fill.trade().symbol().equals(symbol)).toList();
        if (fills.isEmpty()) return "<tr><td colspan=\"4\" class=\"empty\">No fills yet</td></tr>";
        var rows = new StringBuilder();
        for (var fill : fills.reversed()) {
            var trade = fill.trade();
            var orderSide = fill.sides().iterator().next();
            String id = orderSide == OrderSide.BUY ? trade.buyOrderId() : trade.sellOrderId();
            rows.append("<tr><th scope=\"row\">").append(escape(id)).append("</th><td>")
                    .append(side(orderSide)).append("</td><td>").append(currency.format(trade.price()))
                    .append("</td><td>").append(integer.format(trade.quantity())).append("</td></tr>");
        }
        return rows.toString();
    }

    private String level(String side, QuotedPaperTrading.Level level, long available) {
        return "<tr><th scope=\"row\">" + side + "</th><td>"
                + (level == null ? "—" : currency.format(level.price())) + "</td><td>"
                + integer.format(available) + "</td></tr>";
    }

    private static String price(QuotedPaperTrading.Level level) {
        return level == null ? "" : level.price().toPlainString();
    }

    private static String shares(QuotedPaperTrading.Level level) {
        return level == null ? "0" : Long.toString(level.shares());
    }

    private static String field(Map<String, String> values, String name, String fallback) {
        return escape(values.getOrDefault(name, fallback));
    }
}
