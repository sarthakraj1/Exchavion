package com.exchavion.paper;

import com.exchavion.model.OrderSide;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class DashboardView {
    private final PaperTrading trading;
    private final List<String> symbols;
    private final String traderId;
    private final String token;
    private final String template;
    private final NumberFormat currency = NumberFormat.getCurrencyInstance(Locale.US);
    private final NumberFormat integer = NumberFormat.getIntegerInstance(Locale.US);

    DashboardView(PaperTrading trading, List<String> symbols, String traderId, String token, String template) {
        this.trading = trading;
        this.symbols = symbols;
        this.traderId = traderId;
        this.token = token;
        this.template = template;
    }

    String render(String symbol, String notice, boolean error, Map<String, String> form,
                  Map<String, BigDecimal> demoPrices, List<PaperPerformance.Position> performance) {
        var account = trading.account(traderId);
        var reserved = trading.reservedCash(traderId);
        var asks = trading.depth(symbol, OrderSide.SELL);
        var bids = trading.depth(symbol, OrderSide.BUY);
        var message = notice.isBlank() ? "" : """
                <div class="notice %s" role="%s">%s</div>
                """.formatted(error ? "notice-error" : "", error ? "alert" : "status", escape(notice));
        String defaultPrice = asks.isEmpty() ? "" : asks.getFirst().price().toPlainString();
        return template.formatted(symbol, symbolLinks(symbol, demoPrices), dollars(account.cash()), dollars(reserved),
                dollars(account.cash().subtract(reserved)), message, depthRows(bids), depthRows(asks),
                token, checked(form, "side", "BUY", "BUY"), checked(form, "side", "SELL", "BUY"),
                checked(form, "type", "LIMIT", "LIMIT"), checked(form, "type", "MARKET", "LIMIT"),
                escape(form.getOrDefault("quantity", "10")), escape(form.getOrDefault("price", defaultPrice)),
                positions(performance), openOrders(symbol), fills());
    }

    private String symbolLinks(String selected, Map<String, BigDecimal> demoPrices) {
        var html = new StringBuilder();
        for (String symbol : symbols) {
            html.append("<a href=\"/?symbol=").append(symbol).append("\" data-symbol=\"").append(symbol).append("\"");
            if (symbol.equals(selected)) {
                html.append(" aria-current=\"page\"");
            }
            BigDecimal price = demoPrices.get(symbol);
            html.append(" data-demo-price=\"").append(price.toPlainString()).append("\">")
                    .append("<strong>").append(symbol).append("</strong><span class=\"watch-quote\">")
                    .append(dollars(price)).append("</span>")
                    .append("<small class=\"watch-change\"></small></a>");
        }
        return html.toString();
    }

    private String depthRows(List<PaperTrading.PriceLevel> levels) {
        if (levels.isEmpty()) {
            return "<tr><td colspan=\"2\" class=\"empty\">No resting orders</td></tr>";
        }
        var html = new StringBuilder();
        for (var level : levels) {
            html.append("<tr><td>").append(dollars(level.price())).append("</td><td>")
                    .append(integer.format(level.shares())).append("</td></tr>");
        }
        return html.toString();
    }

    private String positions(List<PaperPerformance.Position> positions) {
        if (positions.isEmpty()) {
            return "<tr><td colspan=\"6\" class=\"empty\">No positions yet</td></tr>";
        }
        var html = new StringBuilder();
        for (var position : positions) {
            html.append("<tr><th scope=\"row\">").append(escape(position.symbol())).append("</th><td>")
                    .append(integer.format(position.shares())).append("</td><td>")
                    .append(position.shares() == 0 ? "—" : dollars(position.averageCost())).append("</td><td>")
                    .append(position.shares() == 0 ? "—" : dollars(position.referencePrice())).append("</td>")
                    .append(profitCell(position.realized())).append(profitCell(position.unrealized()))
                    .append("</tr>");
        }
        return html.toString();
    }

    private String profitCell(BigDecimal amount) {
        return switch (amount.setScale(currency.getMaximumFractionDigits(), currency.getRoundingMode()).signum()) {
            case 1 -> "<td class=\"buy\">+" + dollars(amount) + "</td>";
            case -1 -> "<td class=\"sell\">" + dollars(amount) + "</td>";
            default -> "<td>" + dollars(BigDecimal.ZERO) + "</td>";
        };
    }

    private String openOrders(String selected) {
        var orders = trading.openOrders(traderId);
        if (orders.isEmpty()) {
            return "<tr><td colspan=\"6\" class=\"empty\">No open orders</td></tr>";
        }
        var html = new StringBuilder();
        for (var order : orders) {
            html.append("""
                    <tr><td class="order-id">%s</td><th scope="row">%s</th><td>%s</td><td>%s</td><td>%s</td>
                    <td><form action="/cancel" method="post">
                      <input type="hidden" name="token" value="%s">
                      <input type="hidden" name="view" value="%s">
                      <input type="hidden" name="symbol" value="%s">
                      <input type="hidden" name="id" value="%s">
                      <button class="cancel" aria-label="Cancel %s order %s">Cancel</button>
                    </form></td></tr>
                    """.formatted(escape(order.id()), escape(order.symbol()), side(order.side()),
                    dollars(order.price()), integer.format(order.remaining()), token, selected,
                    escape(order.symbol()), escape(order.id()), escape(order.symbol()), escape(order.id())));
        }
        return html.toString();
    }

    private String fills() {
        var fills = trading.fills(traderId);
        if (fills.isEmpty()) {
            return "<tr><td colspan=\"4\" class=\"empty\">No fills yet</td></tr>";
        }
        var html = new StringBuilder();
        for (var fill : fills.reversed()) {
            var trade = fill.trade();
            String side = fill.sides().size() == 2 ? "Buy &amp; sell" : side(fill.sides().iterator().next());
            html.append("<tr><th scope=\"row\">").append(escape(trade.symbol())).append("</th><td>")
                    .append(side).append("</td><td>").append(dollars(trade.price())).append("</td><td>")
                    .append(integer.format(trade.quantity())).append("</td></tr>");
        }
        return html.toString();
    }

    private String dollars(BigDecimal amount) {
        return currency.format(amount);
    }

    private static String side(OrderSide side) {
        return side == OrderSide.BUY ? "<span class=\"buy\">Buy</span>" : "<span class=\"sell\">Sell</span>";
    }

    private static String checked(Map<String, String> form, String field, String value, String fallback) {
        return value.equals(form.getOrDefault(field, fallback)) ? " checked" : "";
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
