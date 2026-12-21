package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderStatus;
import com.exchavion.model.OrderType;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3.MarketLevel;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3.Quote;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class UpstoxPaperTradingTest {
    private static final String NSE = "NSE_EQ|INE002A01018";
    private static final String BSE = "BSE_EQ|INE002A01018";
    private final AtomicReference<Instant> clock = new AtomicReference<>(Instant.parse("2026-12-22T04:00:00Z"));
    private final UpstoxPaperTrading paper = new UpstoxPaperTrading(clock::get);

    @Test
    void fillsAtTheQuotedSideAndRetainsConsumedSizeAcrossUnchangedUpdates() {
        paper.setConnected(true);
        advance();
        update(NSE, 99, 3, 100, 3);

        Order buy = order("buy", NSE, OrderSide.BUY, 5, null);
        var fill = paper.submit(buy).getFirst();
        assertEquals(new BigDecimal("100.0"), fill.price());
        assertEquals(3, fill.quantity());
        assertEquals(OrderStatus.CANCELLED, buy.getStatus());
        assertNull(paper.snapshot(NSE).ask());

        advance();
        update(NSE, 99, 3, 100, 3);
        assertNull(paper.snapshot(NSE).ask());
        assertTrue(paper.submit(order("duplicate-depth", NSE, OrderSide.BUY, 1, null)).isEmpty());
        var sold = paper.submit(order("sell", NSE, OrderSide.SELL, 1, null)).getFirst();
        assertEquals(new BigDecimal("99.0"), sold.price());
        assertEquals(2, paper.snapshot(NSE).shares());
        assertEquals(0, paper.snapshot(BSE).shares());
        assertEquals(new BigDecimal("24799.00"), paper.snapshot(BSE).available());
    }

    @Test
    void fillsWaitingLimitsOnlyWithFreshDepthAfterReconnectionAndMarketReopening() {
        paper.setConnected(true);
        advance();
        update(NSE, 99, 5, 100, 5);
        Order limit = order("waiting", NSE, OrderSide.BUY, 3, "98");
        assertTrue(paper.submit(limit).isEmpty());
        assertEquals(new BigDecimal("24706.00"), paper.snapshot(BSE).available());

        paper.setConnected(false);
        advance();
        update(NSE, 96, 5, 97, 5);
        assertNull(paper.snapshot(NSE).ask());
        assertThrows(IllegalStateException.class, () -> paper.submit(order("offline", NSE, OrderSide.BUY, 1, null)));
        paper.setConnected(true);
        paper.setMarketOpen(NSE, false);
        advance();
        update(NSE, 96, 5, 97, 5);
        assertEquals("Market is closed", paper.snapshot(NSE).status());
        assertEquals(3, limit.getRemainingQuantity());
        assertThrows(IllegalStateException.class, () -> paper.submit(order("closed", NSE, OrderSide.BUY, 1, null)));
        update(BSE, 95, 5, 96, 5);
        assertNotNull(paper.snapshot(BSE).ask());

        paper.setMarketOpen(NSE, true);
        update(NSE, 96, 5, 97, 5);
        assertEquals(3, limit.getRemainingQuantity());
        advance();
        update(NSE, 96, 5, 97, 2);
        assertEquals(1, limit.getRemainingQuantity());
        assertEquals(2, paper.snapshot(NSE).fills().getFirst().quantity());
        assertTrue(paper.cancel(NSE, "waiting"));
        assertEquals(new BigDecimal("24806.00"), paper.snapshot(BSE).available());

        clock.updateAndGet(time -> time.plusSeconds(60));
        assertEquals("Quote is stale", paper.snapshot(NSE).status());
        assertThrows(IllegalStateException.class, () -> paper.submit(order("expired", NSE, OrderSide.BUY, 1, null)));
    }

    private void update(String key, double bid, long bidShares, double ask, long askShares) {
        var depth = MarketLevel.newBuilder().addBidAskQuote(Quote.newBuilder()
                .setBidP(bid).setBidQ(bidShares).setAskP(ask).setAskQ(askShares)).build();
        paper.update(key, clock.get().toEpochMilli(), depth);
    }

    private void advance() {
        clock.updateAndGet(time -> time.plusMillis(1));
    }

    private Order order(String id, String key, OrderSide side, long shares, String limit) {
        return new Order(id, "demo", key, side, limit == null ? OrderType.MARKET : OrderType.LIMIT,
                limit == null ? null : new BigDecimal(limit), shares, clock.get());
    }
}
