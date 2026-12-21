package com.exchavion.model;

import java.math.BigDecimal;

/** Immutable snapshot of one execution at the resting order's price. */
public record Trade(String symbol, String buyOrderId, String sellOrderId,
                    BigDecimal price, long quantity) {
    public Trade {
        if (symbol == null || symbol.isBlank()
                || buyOrderId == null || buyOrderId.isBlank()
                || sellOrderId == null || sellOrderId.isBlank()) {
            throw new IllegalArgumentException("Symbol and order IDs are required");
        }
        if (price == null || price.signum() <= 0 || quantity <= 0) {
            throw new IllegalArgumentException("Trade price and quantity must be positive");
        }
    }
}
