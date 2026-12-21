package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderStatus;
import com.exchavion.model.OrderType;
import com.exchavion.model.PaperAccount;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.exchavion.model.OrderSide.BUY;
import static com.exchavion.model.OrderSide.SELL;
import static org.junit.jupiter.api.Assertions.*;

class PaperTradingTest {
    @Test
    void restingBuyReservesCashAndCancellationLetsTheRejectedOrderBeRetried() {
        var trading = new PaperTrading("ABC", Map.of("buyer", account("10.00", 0)));
        Order resting = order("B1", "buyer", BUY, "3.00", 2);
        Order next = order("B2", "buyer", BUY, "5.00", 1);
        assertTrue(trading.submit(resting).isEmpty());

        assertThrows(IllegalStateException.class, () -> trading.submit(next));
        assertEquals(OrderStatus.NEW, next.getStatus());
        assertFalse(trading.cancel("B2"));
        assertEquals(account("10.00", 0), trading.account("buyer"));
        assertTrue(trading.cancel("B1"));
        assertTrue(trading.submit(next).isEmpty());
        assertTrue(trading.cancel("B2"));
    }

    @Test
    void partialBuyReservesOnlyItsRemainderAndReleasesPriceImprovement() {
        var trading = new PaperTrading("ABC", Map.of(
                "buyer", account("15.00", 0), "seller", account("0.00", 1)));
        trading.submit(order("S1", "seller", SELL, "2.00", 1));
        Order buy = order("B1", "buyer", BUY, "5.00", 3);
        assertEquals(1, trading.submit(buy).size());
        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.getStatus());
        assertEquals(account("13.00", 1), trading.account("buyer"));
        assertEquals(account("2.00", 0), trading.account("seller"));

        assertTrue(trading.submit(order("B2", "buyer", BUY, "3.00", 1)).isEmpty());
        Order extra = order("B3", "buyer", BUY, "1.00", 1);
        assertThrows(IllegalStateException.class, () -> trading.submit(extra));
        assertTrue(trading.cancel("B1"));
        assertTrue(trading.submit(extra).isEmpty());
    }

    @Test
    void sharesReservedByAPartiallyFilledSellAreReleasedOnCancellation() {
        var trading = new PaperTrading("ABC", Map.of(
                "buyer", account("5.00", 0), "seller", account("0.00", 3)));
        trading.submit(order("B1", "buyer", BUY, "5.00", 1));
        Order sell = order("S1", "seller", SELL, "5.00", 3);
        trading.submit(sell);

        Order next = order("S2", "seller", SELL, null, 2);
        assertEquals(account("5.00", 2), trading.account("seller"));
        assertThrows(IllegalStateException.class, () -> trading.submit(next));
        assertEquals(OrderStatus.NEW, next.getStatus());
        assertTrue(trading.cancel("S1"));
        assertTrue(trading.submit(next).isEmpty());
        assertEquals(OrderStatus.CANCELLED, next.getStatus());
        assertEquals(account("5.00", 2), trading.account("seller"));
    }

    @Test
    void marketBuyChecksCashAcrossPriceLevelsBeforeAnySharesTrade() {
        var trading = new PaperTrading("ABC", Map.of(
                "buyer", account("12.00", 0), "seller", account("0.00", 3)));
        Order expensive = order("S2", "seller", SELL, "5.00", 2);
        Order cheap = order("S1", "seller", SELL, "2.00", 1);
        trading.submit(expensive);
        trading.submit(cheap);
        trading.submit(order("B1", "buyer", BUY, "1.00", 1));

        Order market = order("B2", "buyer", BUY, null, 4);
        assertThrows(IllegalStateException.class, () -> trading.submit(market));
        assertEquals(OrderStatus.NEW, market.getStatus());
        assertEquals(1, cheap.getRemainingQuantity());
        assertEquals(2, expensive.getRemainingQuantity());
        assertEquals(account("12.00", 0), trading.account("buyer"));
        assertTrue(trading.tradeHistory("buyer").isEmpty());

        assertTrue(trading.cancel("B1"));
        var fills = trading.submit(market);
        assertEquals(2, fills.size());
        assertEquals("S1", fills.getFirst().sellOrderId());
        assertEquals("S2", fills.getLast().sellOrderId());
        assertEquals(OrderStatus.CANCELLED, market.getStatus());
        assertEquals(1, market.getRemainingQuantity());
        assertEquals(account("0.00", 3), trading.account("buyer"));
        assertEquals(account("12.00", 0), trading.account("seller"));
        assertEquals(fills, trading.tradeHistory("buyer"));
        assertEquals(fills, trading.tradeHistory("seller"));
    }

    @Test
    void rejectsBuysThatWouldExceedShareCapacityIncludingOpenBuys() {
        var trading = new PaperTrading("ABC", Map.of("buyer", account("10.00", Long.MAX_VALUE - 1)));
        trading.submit(order("B1", "buyer", BUY, "1.00", 1));
        Order extra = order("B2", "buyer", BUY, "1.00", 1);

        assertThrows(IllegalStateException.class, () -> trading.submit(extra));
        assertEquals(OrderStatus.NEW, extra.getStatus());
    }

    @Test
    void buysAcrossSymbolsShareAvailableCashAndCancelBySymbol() {
        var trading = PaperTrading.forSymbols(Set.of("ABC", "XYZ"), Map.of("buyer", account("10.00", 0)));
        Order abc = order("B1", "buyer", BUY, "6.00", 1);
        Order xyz = order("B1", "buyer", "XYZ", BUY, "4.00", 1);
        Order extra = order("B2", "buyer", "XYZ", BUY, "5.00", 1);
        trading.submit(abc);
        assertThrows(IllegalStateException.class, () -> trading.submit(extra));
        assertEquals(OrderStatus.NEW, extra.getStatus());
        trading.submit(xyz);

        assertThrows(IllegalStateException.class, () -> trading.cancel("B1"));
        assertTrue(trading.cancel("ABC", "B1"));
        assertEquals(OrderStatus.CANCELLED, abc.getStatus());
        assertEquals(OrderStatus.NEW, xyz.getStatus());
        assertTrue(trading.submit(extra).isEmpty());
        assertTrue(trading.cancel("XYZ", "B1"));
        assertEquals(account("10.00", 0), trading.account("buyer"));
    }

    @Test
    void aSaleInOneSymbolFundsAMarketBuyInAnotherAndBothFillsAreRecorded() {
        var trading = PaperTrading.forSymbols(Set.of("ABC", "XYZ"), Map.of(
                "trader", account("0.00", 2),
                "other", new PaperAccount(new BigDecimal("6.00"), Map.of("XYZ", 1L))));
        trading.submit(order("S1", "other", "XYZ", SELL, "6.00", 1));
        Order marketBuy = order("B1", "trader", "XYZ", BUY, null, 1);
        assertThrows(IllegalStateException.class, () -> trading.submit(marketBuy));
        assertEquals(OrderStatus.NEW, marketBuy.getStatus());

        trading.submit(order("B1", "other", BUY, "3.00", 2));
        var abcFill = trading.submit(order("S1", "trader", SELL, "3.00", 2)).getFirst();
        var xyzFill = trading.submit(marketBuy).getFirst();
        assertEquals(new PaperAccount(new BigDecimal("0.00"), Map.of("XYZ", 1L)), trading.account("trader"));
        assertEquals(account("6.00", 2), trading.account("other"));
        assertEquals(List.of(abcFill, xyzFill), trading.tradeHistory("trader"));
        assertEquals(List.of(abcFill, xyzFill), trading.tradeHistory("other"));
    }

    @Test
    void sellsReserveOnlySharesOfTheirOwnSymbol() {
        var trading = PaperTrading.forSymbols(Set.of("ABC", "XYZ"), Map.of("seller",
                new PaperAccount(BigDecimal.ZERO, Map.of("ABC", 10L, "XYZ", 1L))));
        trading.submit(order("S1", "seller", SELL, "5.00", 10));

        Order xyzTooLarge = order("S1", "seller", "XYZ", SELL, "5.00", 2);
        assertThrows(IllegalStateException.class, () -> trading.submit(xyzTooLarge));
        assertEquals(OrderStatus.NEW, xyzTooLarge.getStatus());
        assertTrue(trading.submit(order("S1", "seller", "XYZ", SELL, "5.00", 1)).isEmpty());
        assertTrue(trading.cancel("ABC", "S1"));
        assertTrue(trading.cancel("XYZ", "S1"));
    }

    private static Order order(String id, String trader, OrderSide side, String price, long shares) {
        return order(id, trader, "ABC", side, price, shares);
    }

    private static Order order(String id, String trader, String symbol, OrderSide side, String price, long shares) {
        return new Order(id, trader, symbol, side,
                price == null ? OrderType.MARKET : OrderType.LIMIT,
                price == null ? null : new BigDecimal(price), shares, Instant.EPOCH);
    }

    private static PaperAccount account(String cash, long shares) {
        return new PaperAccount(new BigDecimal(cash), shares == 0 ? Map.of() : Map.of("ABC", shares));
    }
}
