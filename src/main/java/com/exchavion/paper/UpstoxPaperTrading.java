package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.PaperAccount;
import com.exchavion.model.Trade;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;

/** Local paper ledger driven by Upstox depth. Access is serialized by the quote stream. */
final class UpstoxPaperTrading {
    record Fill(String orderId, OrderSide side, BigDecimal price, long quantity) {}
    record Snapshot(BigDecimal cash, BigDecimal available, long shares, String status,
                    QuotedPaperTrading.Level bid, QuotedPaperTrading.Level ask,
                    List<QuotedPaperTrading.OpenOrder> orders, List<Fill> fills) {}

    private final QuotedPaperTrading trading;

    UpstoxPaperTrading(InstantSource clock) {
        trading = new QuotedPaperTrading("demo", new PaperAccount(new BigDecimal("25000.00"), Map.of()), clock);
        trading.setFeedConnected(false);
    }

    void setConnected(boolean connected) {
        trading.setFeedConnected(connected);
    }

    void setMarketOpen(String key, boolean open) {
        trading.setMarketOpen(key, open);
    }

    void update(String key, long timestamp, MarketDataFeedV3.MarketLevel depth) {
        if (timestamp <= 0) return;
        QuotedPaperTrading.Level bid = null;
        QuotedPaperTrading.Level ask = null;
        for (var row : depth.getBidAskQuoteList()) {
            if (bid == null) bid = level(row.getBidP(), row.getBidQ());
            if (ask == null) ask = level(row.getAskP(), row.getAskQ());
            if (bid != null && ask != null) break;
        }
        if (bid != null && ask != null && bid.price().compareTo(ask.price()) > 0) {
            bid = null;
            ask = null;
        }
        trading.updateStreamingQuote(new QuotedPaperTrading.Quote(key, Instant.ofEpochMilli(timestamp), bid, ask));
    }

    List<Trade> submit(Order order) {
        return trading.submit(order);
    }

    boolean cancel(String key, String orderId) {
        return trading.cancel(key, orderId);
    }

    boolean hasOrders(String key) {
        return !trading.openOrders(key).isEmpty();
    }

    Snapshot snapshot(String key) {
        var stock = trading.account();
        var status = trading.quoteStatus(key);
        var depth = status == QuotedPaperTrading.QuoteStatus.FRESH ? trading.quoteDepth(key) : null;
        var recent = trading.fills().reversed().stream().filter(fill -> fill.trade().symbol().equals(key))
                .limit(20).map(fill -> {
                    Trade trade = fill.trade();
                    OrderSide side = fill.sides().iterator().next();
                    String id = side == OrderSide.BUY ? trade.buyOrderId() : trade.sellOrderId();
                    return new Fill(id, side, trade.price(), trade.quantity());
                }).toList();
        return new Snapshot(stock.cash(), trading.availableCash(), stock.shares(key), status.description,
                depth == null ? null : remaining(depth.quote().bid(), depth.bidShares()),
                depth == null ? null : remaining(depth.quote().ask(), depth.askShares()),
                trading.openOrders(key), recent);
    }

    private static QuotedPaperTrading.Level level(double price, long shares) {
        return Double.isFinite(price) && price > 0 && shares > 0
                ? new QuotedPaperTrading.Level(BigDecimal.valueOf(price), shares) : null;
    }

    private static QuotedPaperTrading.Level remaining(QuotedPaperTrading.Level level, long shares) {
        return shares > 0 ? new QuotedPaperTrading.Level(level.price(), shares) : null;
    }
}
