package com.exchavion.paper;

import com.exchavion.model.OrderSide;
import com.exchavion.model.Trade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.exchavion.model.OrderSide.BUY;
import static com.exchavion.model.OrderSide.SELL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PaperPerformanceTest {
    @Test
    void usesWeightedAverageCostForPartialSalesAndValuesRemainingShares() {
        var result = PaperPerformance.calculate(Map.of("ABC", 10L), Map.of("ABC", decimal("100")),
                List.of(fill("1", 10, "120", BUY), fill("2", 5, "130", SELL),
                        fill("3", 1, "999", BUY, SELL)), Map.of("ABC", decimal("105"))).getFirst();

        assertEquals(15, result.shares());
        assertAmount("110", result.averageCost());
        assertAmount("100", result.realized());
        assertAmount("-75", result.unrealized());
    }

    @Test
    void closesOutFractionalCostAndCarriesRealizedProfitIntoAReopenedPosition() {
        var fills = List.of(fill("1", 1, "2", BUY), fill("2", 1, "3", SELL), fill("3", 2, "2", SELL));
        var closed = PaperPerformance.calculate(Map.of("ABC", 2L), Map.of("ABC", decimal("1")),
                fills, Map.of()).getFirst();
        assertEquals(0, closed.shares());
        assertNull(closed.averageCost());
        assertAmount("3", closed.realized());
        assertAmount("0", closed.unrealized());

        var reopened = PaperPerformance.calculate(Map.of("ABC", 2L), Map.of("ABC", decimal("1")),
                List.of(fills.get(0), fills.get(1), fills.get(2), fill("4", 2, "4", BUY)),
                Map.of("ABC", decimal("5"))).getFirst();
        assertAmount("4", reopened.averageCost());
        assertAmount("3", reopened.realized());
        assertAmount("2", reopened.unrealized());
    }

    private static PaperLedger.TraderFill fill(String id, long shares, String price, OrderSide... sides) {
        return new PaperLedger.TraderFill(new Trade("ABC", "B" + id, "S" + id, decimal(price), shares),
                Set.of(sides));
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, decimal(expected).compareTo(actual), "Expected " + expected + ", got " + actual);
    }
}
