package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderStatus;
import com.exchavion.model.OrderType;
import com.exchavion.model.PaperAccount;
import com.exchavion.model.Trade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static com.exchavion.model.OrderSide.BUY;
import static com.exchavion.model.OrderSide.SELL;
import static org.junit.jupiter.api.Assertions.*;

class QuotedPaperTradingTest {
    @Test
    void marketOrdersFillAtTheOppositeQuoteAndCancelAnyRemainder() {
        var trading = tradingWith(money("250.00"), Map.of("ABC", 6L));
        trading.updateQuote(quote("ABC", 1, "99.00", 2, "101.00", 2));
        Order buy = order("B1", "ABC", BUY, 5, null);
        Order sell = order("S1", "ABC", SELL, 4, null);

        Trade bought = trading.submit(buy).getFirst();
        Trade sold = trading.submit(sell).getFirst();
        assertEquals(money("101.00"), bought.price());
        assertEquals(money("99.00"), sold.price());
        assertEquals(2, bought.quantity());
        assertEquals(2, sold.quantity());
        assertEquals(OrderStatus.CANCELLED, buy.getStatus());
        assertEquals(OrderStatus.CANCELLED, sell.getStatus());
        assertEquals(3, buy.getRemainingQuantity());
        assertEquals(2, sell.getRemainingQuantity());
        assertEquals(new PaperAccount(money("246.00"), Map.of("ABC", 6L)), trading.account());
        assertEquals(List.of(bought, sold), trading.tradeHistory());
    }

    @Test
    void newerQuoteFillsRestingOrdersByPriceThenAcceptanceAndDoesNotReuseSize() {
        var trading = tradingWith(money("1000.00"), Map.of());
        trading.updateQuote(quote("ABC", 1, "99.00", 2, "102.00", 4));
        Order low = order("B1", "ABC", BUY, 2, "100.00");
        Order early = order("B2", "ABC", BUY, 2, "101.00");
        Order late = order("B3", "ABC", BUY, 2, "101.00");
        assertTrue(trading.submit(low).isEmpty());
        assertTrue(trading.submit(early).isEmpty());
        assertTrue(trading.submit(late).isEmpty());

        var next = quote("ABC", 2, "98.00", 2, "99.00", 3);
        List<Trade> fills = trading.updateQuote(next);
        assertEquals(List.of("B2", "B3"), fills.stream().map(Trade::buyOrderId).toList());
        assertEquals(List.of(2L, 1L), fills.stream().map(Trade::quantity).toList());
        assertTrue(fills.stream().allMatch(fill -> fill.price().equals(money("99.00"))));
        assertEquals(OrderStatus.NEW, low.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, late.getStatus());
        assertEquals(money("402.00"), trading.availableCash());
        assertTrue(trading.updateQuote(next).isEmpty());
        assertTrue(trading.updateQuote(quote("ABC", 1, "98.00", 2, "99.00", 20)).isEmpty());
        assertTrue(trading.submit(order("B4", "ABC", BUY, 1, null)).isEmpty());
        assertEquals(fills, trading.tradeHistory());
    }

    @Test
    void cashReservationsAcrossSymbolsBlockOrdersAndCancellationReleasesThem() {
        var trading = tradingWith(money("150.00"), Map.of());
        trading.updateQuote(quote("XYZ", 1, "59.00", 1, "60.00", 1));
        Order resting = order("B1", "ABC", BUY, 1, "100.00");
        Order market = order("B1", "XYZ", BUY, 1, null);
        trading.submit(resting);
        assertEquals(money("50.00"), trading.availableCash());
        assertThrows(IllegalStateException.class, () -> trading.submit(market));
        assertEquals(OrderStatus.NEW, market.getStatus());

        assertTrue(trading.cancel("ABC", "B1"));
        assertEquals(money("150.00"), trading.availableCash());
        assertEquals(1, trading.submit(market).getFirst().quantity());
        assertEquals(money("90.00"), trading.availableCash());
    }

    @Test
    void sellLimitWaitsForABidAtOrAboveItsPriceAndReservesShares() {
        var trading = tradingWith(money("0.00"), Map.of("ABC", 3L));
        trading.updateQuote(quote("ABC", 1, "99.00", 4, "101.00", 4));
        Order sell = order("S1", "ABC", SELL, 3, "100.00");
        assertTrue(trading.submit(sell).isEmpty());
        assertThrows(IllegalStateException.class, () -> trading.submit(order("S2", "ABC", SELL, 1, null)));

        Trade fill = trading.updateQuote(quote("ABC", 2, "101.00", 2, "102.00", 2)).getFirst();
        assertEquals(2, fill.quantity());
        assertEquals(money("101.00"), fill.price());
        assertEquals(1, sell.getRemainingQuantity());
        assertEquals(new PaperAccount(money("202.00"), Map.of("ABC", 1L)), trading.account());
    }

    @Test
    void staleLiquidityCannotFillNewOrWaitingOrdersAndOnlyAFreshUpdateResumesFills() {
        var now = new AtomicReference<>(Instant.EPOCH.plusSeconds(1));
        var trading = new QuotedPaperTrading("demo", new PaperAccount(money("1000.00"), Map.of()), now::get);
        var initial = quote("ABC", 1, "99.00", 6, "101.00", 6);
        trading.updateQuote(initial);

        now.set(Instant.EPOCH.plusSeconds(61).minusNanos(1));
        assertEquals(1, trading.submit(order("B1", "ABC", BUY, 1, null)).getFirst().quantity());

        now.set(Instant.EPOCH.plusSeconds(61));
        var market = order("B2", "ABC", BUY, 1, null);
        assertThrows(IllegalStateException.class, () -> trading.submit(market));
        assertEquals(OrderStatus.NEW, market.getStatus());
        var limit = order("B3", "ABC", BUY, 2, "101.00");
        assertTrue(trading.submit(limit).isEmpty());
        assertEquals(money("697.00"), trading.availableCash());

        now.set(Instant.EPOCH.plusSeconds(62));
        assertTrue(trading.updateQuote(initial).isEmpty());
        assertTrue(trading.updateQuote(quote("ABC", 2, "98.00", 6, "99.00", 3)).isEmpty());
        assertTrue(trading.updateQuote(quote("ABC", 63, "98.00", 6, "99.00", 3)).isEmpty());
        assertEquals(1, trading.tradeHistory().size());
        assertEquals(1, trading.account().shares("ABC"));
        assertEquals(OrderStatus.NEW, limit.getStatus());

        Trade fill = trading.updateQuote(quote("ABC", 62, "98.00", 6, "99.00", 3)).getFirst();
        assertEquals(money("99.00"), fill.price());
        assertEquals(2, fill.quantity());
        assertEquals(OrderStatus.FILLED, limit.getStatus());
        assertEquals(1, trading.submit(market).getFirst().quantity());
        assertEquals(money("602.00"), trading.availableCash());
    }

    @Test
    void eachGateBlocksUpdatesAndResumeRequiresAQuoteAfterBothTransitions() {
        var now = new AtomicReference<>(Instant.EPOCH.plusSeconds(1));
        var trading = new QuotedPaperTrading("demo", new PaperAccount(money("1000.00"), Map.of()), now::get);
        trading.updateQuote(quote("ABC", 1, "99.00", 6, "101.00", 6));
        var order = order("B1", "ABC", BUY, 2, "100.00");
        assertTrue(trading.submit(order).isEmpty());

        now.set(Instant.EPOCH.plusSeconds(2));
        trading.setFeedConnected(false);
        assertTrue(trading.updateQuote(quote("ABC", 2, "98.00", 6, "99.00", 6)).isEmpty());
        trading.setMarketOpen("ABC", false);

        now.set(Instant.EPOCH.plusSeconds(3));
        trading.setFeedConnected(true);
        now.set(Instant.EPOCH.plusSeconds(4));
        assertTrue(trading.updateQuote(quote("ABC", 4, "98.00", 6, "99.00", 6)).isEmpty());
        trading.updateQuote(quote("XYZ", 4, "19.00", 6, "20.00", 6));
        assertEquals(1, trading.submit(order("B2", "XYZ", BUY, 1, null)).size());
        assertEquals(money("780.00"), trading.availableCash());

        now.set(Instant.EPOCH.plusSeconds(5));
        trading.setMarketOpen("ABC", true);
        assertThrows(IllegalStateException.class, () -> trading.submit(order("B3", "ABC", BUY, 1, null)));
        now.set(Instant.EPOCH.plusSeconds(6));
        assertTrue(trading.updateQuote(quote("ABC", 4, "98.00", 6, "99.00", 6)).isEmpty());
        assertTrue(trading.updateQuote(quote("ABC", 5, "98.00", 6, "99.00", 6)).isEmpty());
        assertEquals(OrderStatus.NEW, order.getStatus());
        assertEquals(0, trading.account().shares("ABC"));

        trading.setMarketOpen("ABC", true);
        assertEquals(2, trading.updateQuote(quote("ABC", 6, "98.00", 6, "99.00", 6)).getFirst().quantity());
        assertEquals(OrderStatus.FILLED, order.getStatus());
        assertEquals(money("782.00"), trading.availableCash());
    }

    private static QuotedPaperTrading tradingWith(BigDecimal cash, Map<String, Long> positions) {
        return new QuotedPaperTrading("demo", new PaperAccount(cash, positions),
                InstantSource.fixed(Instant.EPOCH.plusSeconds(3)));
    }

    private static QuotedPaperTrading.Quote quote(String symbol, long second, String bid, long bidSize,
                                                  String ask, long askSize) {
        return new QuotedPaperTrading.Quote(symbol, Instant.EPOCH.plusSeconds(second),
                new QuotedPaperTrading.Level(money(bid), bidSize),
                new QuotedPaperTrading.Level(money(ask), askSize));
    }

    private static Order order(String id, String symbol, OrderSide side, long quantity, String limit) {
        return new Order(id, "demo", symbol, side, limit == null ? OrderType.MARKET : OrderType.LIMIT,
                limit == null ? null : money(limit), quantity, Instant.EPOCH);
    }

    private static BigDecimal money(String amount) {
        return new BigDecimal(amount);
    }
}
