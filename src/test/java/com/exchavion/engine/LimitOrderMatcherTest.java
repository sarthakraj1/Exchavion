package com.exchavion.engine;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static com.exchavion.engine.LimitOrderMatcher.canMatch;
import static com.exchavion.model.OrderSide.*;
import static org.junit.jupiter.api.Assertions.*;

class LimitOrderMatcherTest {

    private Order limit(String id, String symbol, OrderSide side, String price) {
        return new Order(id, "trader-" + id, symbol, side, OrderType.LIMIT,
                new BigDecimal(price), 10, Instant.EPOCH);
    }

    private final Order buy = limit("B", "ABC", BUY, "100.00");
    private final Order sell = limit("S", "ABC", SELL, "99");

    @Test
    void crossedPricesMatchInEitherArrivalOrderWithoutFilling() {
        assertTrue(canMatch(buy, sell));
        assertTrue(canMatch(sell, buy));
        assertEquals(10, buy.getRemainingQuantity());
        assertEquals(10, sell.getRemainingQuantity());
    }

    @Test
    void equalPricesMatchAcrossDecimalScales() {
        assertTrue(canMatch(buy, limit("S2", "ABC", SELL, "100")));
    }

    @Test
    void bidBelowAskDoesNotMatch() {
        Order higherAsk = limit("S2", "ABC", SELL, "100.01");
        assertFalse(canMatch(buy, higherAsk));
        assertFalse(canMatch(higherAsk, buy));
    }

    @Test
    void requiresOppositeSidesAndSameSymbol() {
        assertFalse(canMatch(buy, limit("B2", "ABC", BUY, "99")));
        assertFalse(canMatch(buy, limit("S2", "XYZ", SELL, "99")));
    }

    @Test
    void partialFillRemainsEligibleUntilCancelled() {
        buy.fill(4);
        assertTrue(canMatch(sell, buy));
        buy.cancel();
        assertFalse(canMatch(sell, buy));
    }

    @Test
    void filledOrderCannotMatch() {
        sell.fill(10);
        assertFalse(canMatch(sell, buy));
    }

    @Test
    void marketOrderCanMatchOnlyAsTheIncomingOrder() {
        Order market = new Order("M", "T", "ABC", SELL, OrderType.MARKET,
                null, 10, Instant.EPOCH);
        assertFalse(canMatch(buy, market));
        assertTrue(canMatch(market, buy));
    }
}
