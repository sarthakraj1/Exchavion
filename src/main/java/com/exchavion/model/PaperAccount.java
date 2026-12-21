package com.exchavion.model;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** An immutable snapshot of virtual cash and whole-share holdings. */
public record PaperAccount(BigDecimal cash, Map<String, Long> positions) {
    public PaperAccount {
        Objects.requireNonNull(cash, "cash");
        if (cash.signum() < 0) {
            throw new IllegalArgumentException("Cash must be nonnegative");
        }
        positions = Map.copyOf(positions);
        for (var position : positions.entrySet()) {
            if (position.getKey().isBlank() || position.getValue() <= 0) {
                throw new IllegalArgumentException("Positions require a symbol and positive quantity");
            }
        }
    }

    public long shares(String symbol) {
        return positions.getOrDefault(symbol, 0L);
    }

    /**
     * Returns the account after one execution. The caller supplies the
     * participating account and its side and applies each fill once.
     *
     * @throws IllegalStateException if cash or shares are insufficient
     * @throws ArithmeticException if the new share count exceeds Long.MAX_VALUE
     */
    public PaperAccount applyTrade(Trade trade, OrderSide side) {
        Objects.requireNonNull(trade, "trade");
        Objects.requireNonNull(side, "side");

        BigDecimal value = trade.price().multiply(BigDecimal.valueOf(trade.quantity()));
        long heldShares = shares(trade.symbol());
        BigDecimal nextCash;
        long nextShares;
        if (side == OrderSide.BUY) {
            if (cash.compareTo(value) < 0) {
                throw new IllegalStateException("Insufficient cash");
            }
            nextCash = cash.subtract(value);
            nextShares = Math.addExact(heldShares, trade.quantity());
        } else {
            if (heldShares < trade.quantity()) {
                throw new IllegalStateException("Insufficient shares of " + trade.symbol());
            }
            nextCash = cash.add(value);
            nextShares = heldShares - trade.quantity();
        }

        var nextPositions = new HashMap<>(positions);
        if (nextShares == 0) {
            nextPositions.remove(trade.symbol());
        } else {
            nextPositions.put(trade.symbol(), nextShares);
        }
        return new PaperAccount(nextCash, nextPositions);
    }
}
