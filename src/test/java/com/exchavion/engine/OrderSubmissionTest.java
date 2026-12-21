package com.exchavion.engine;

import com.exchavion.model.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static com.exchavion.model.OrderSide.*;
import static org.junit.jupiter.api.Assertions.*;

class OrderSubmissionTest {
    private final MatchingEngine engine = new MatchingEngine("ABC");

    private Order limit(String id, OrderSide side, long price, long quantity) {
        return new Order(id, "T" + id, "ABC", side, OrderType.LIMIT,
                BigDecimal.valueOf(price), quantity, Instant.EPOCH);
    }

    @Test
    void sweepStopsAtLimitAndLaterSellerFillsRemainingBid() {
        Order s4 = limit("S4", SELL, 103, 50);
        assertTrue(engine.submit(s4).isEmpty());
        engine.submit(limit("S3", SELL, 102, 40));
        engine.submit(limit("S2", SELL, 101, 30));
        engine.submit(limit("S1", SELL, 100, 20));

        Order buy = limit("B1", BUY, 102, 100);
        List<Trade> trades = engine.submit(buy);
        assertEquals(List.of(
                new Trade("ABC", "B1", "S1", BigDecimal.valueOf(100), 20),
                new Trade("ABC", "B1", "S2", BigDecimal.valueOf(101), 30),
                new Trade("ABC", "B1", "S3", BigDecimal.valueOf(102), 40)), trades);
        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.getStatus());
        assertEquals(10, buy.getRemainingQuantity());
        assertEquals(50, s4.getRemainingQuantity());

        assertEquals(List.of(new Trade("ABC", "B1", "S5", BigDecimal.valueOf(102), 10)),
                engine.submit(limit("S5", SELL, 101, 10)));
        assertEquals(OrderStatus.FILLED, buy.getStatus());
    }

    @Test
    void sellerTakesBestBidsInArrivalOrderAndStopsWhenFilled() {
        Order lower = limit("B1", BUY, 100, 10);
        Order last = limit("B3", BUY, 101, 10);
        engine.submit(lower);
        engine.submit(limit("B2", BUY, 101, 10));
        engine.submit(last);
        Order sell = limit("S", SELL, 99, 15);
        List<Trade> trades = engine.submit(sell);
        assertEquals(List.of("B2", "B3"), trades.stream().map(Trade::buyOrderId).toList());
        assertEquals(OrderStatus.FILLED, sell.getStatus());
        assertEquals(5, last.getRemainingQuantity());
        assertEquals(10, lower.getRemainingQuantity());
    }

    @Test
    void duplicateIdCannotExecuteAgainstOriginal() {
        Order buy = limit("B", BUY, 102, 10);
        engine.submit(buy);
        assertThrows(IllegalArgumentException.class, () -> engine.submit(limit("B", SELL, 100, 10)));
        assertEquals(10, buy.getRemainingQuantity());
    }

    @Test
    void invalidSubmissionsDoNotReserveIds() {
        Order other = new Order("A", "T", "XYZ", BUY, OrderType.LIMIT, BigDecimal.ONE, 1, Instant.EPOCH);
        Order closed = limit("A", BUY, 100, 1);
        closed.cancel();
        for (Order order : List.of(other, closed)) {
            assertThrows(IllegalArgumentException.class, () -> engine.submit(order));
        }
        assertTrue(engine.submit(limit("A", BUY, 100, 1)).isEmpty());
    }

    @Test
    void marketBuyConsumesAvailableAsksAndCancelsRemainder() {
        engine.submit(limit("S3", SELL, 120, 10));
        engine.submit(limit("S1", SELL, 100, 20));
        engine.submit(limit("S2", SELL, 105, 30));
        Order buy = new Order("M", "T", "ABC", BUY, OrderType.MARKET, null, 100, Instant.EPOCH);

        assertEquals(List.of(
                new Trade("ABC", "M", "S1", BigDecimal.valueOf(100), 20),
                new Trade("ABC", "M", "S2", BigDecimal.valueOf(105), 30),
                new Trade("ABC", "M", "S3", BigDecimal.valueOf(120), 10)), engine.submit(buy));
        assertEquals(OrderStatus.CANCELLED, buy.getStatus());
        assertEquals(60, buy.getFilledQuantity());
        assertEquals(40, buy.getRemainingQuantity());
        assertTrue(engine.submit(limit("S4", SELL, 90, 40)).isEmpty());
    }

    @Test
    void marketSellTakesBestBidAndStaysFilled() {
        engine.submit(limit("B1", BUY, 100, 10));
        engine.submit(limit("B2", BUY, 105, 10));
        Order sell = new Order("M", "T", "ABC", SELL, OrderType.MARKET, null, 5, Instant.EPOCH);

        assertEquals(List.of(new Trade("ABC", "B2", "M", BigDecimal.valueOf(105), 5)),
                engine.submit(sell));
        assertEquals(OrderStatus.FILLED, sell.getStatus());
    }

    @Test
    void marketOrderOnEmptyBookCancelsInFull() {
        Order sell = new Order("M", "T", "ABC", SELL, OrderType.MARKET, null, 5, Instant.EPOCH);
        assertTrue(engine.submit(sell).isEmpty());
        assertEquals(OrderStatus.CANCELLED, sell.getStatus());
        assertEquals(5, sell.getRemainingQuantity());
    }

    @Test
    void cancellingPartiallyFilledOrderPreservesFillsAndSkipsItsRemainder() {
        Order first = limit("S1", SELL, 100, 10);
        engine.submit(first);
        engine.submit(limit("S2", SELL, 100, 10));
        engine.submit(limit("B1", BUY, 100, 4));

        assertTrue(engine.cancel("S1"));
        assertFalse(engine.cancel("S1"));
        assertFalse(engine.cancel("B1"));
        assertFalse(engine.cancel("missing"));
        assertEquals(OrderStatus.CANCELLED, first.getStatus());
        assertEquals(4, first.getFilledQuantity());
        assertEquals(6, first.getRemainingQuantity());
        assertEquals("S2", engine.submit(limit("B2", BUY, 100, 5)).getFirst().sellOrderId());
    }
}
