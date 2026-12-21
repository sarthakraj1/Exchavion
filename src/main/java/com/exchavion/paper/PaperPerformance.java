package com.exchavion.paper;

import com.exchavion.model.OrderSide;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Values a trader's positions using weighted-average cost and supplied reference prices. */
final class PaperPerformance {
    private static final MathContext PRECISION = MathContext.DECIMAL128;

    record Position(String symbol, long shares, BigDecimal averageCost, BigDecimal referencePrice,
                    BigDecimal realized, BigDecimal unrealized) {}

    private record Cost(long shares, BigDecimal total, BigDecimal realized) {}

    private PaperPerformance() {}

    static List<Position> calculate(Map<String, Long> openingPositions, Map<String, BigDecimal> openingCosts,
                                    List<PaperLedger.TraderFill> fills, Map<String, BigDecimal> referencePrices) {
        Map<String, Cost> costs = new TreeMap<>();
        openingPositions.forEach((symbol, shares) -> costs.put(symbol,
                new Cost(shares, positivePrice(openingCosts, symbol).multiply(BigDecimal.valueOf(shares)),
                        BigDecimal.ZERO)));

        for (var fill : fills) {
            // A self-trade leaves the position and its cost unchanged.
            if (fill.sides().size() == 2) {
                continue;
            }
            var trade = fill.trade();
            Cost cost = costs.getOrDefault(trade.symbol(), new Cost(0, BigDecimal.ZERO, BigDecimal.ZERO));
            BigDecimal quantity = BigDecimal.valueOf(trade.quantity());
            BigDecimal amount = trade.price().multiply(quantity);
            if (fill.sides().contains(OrderSide.BUY)) {
                costs.put(trade.symbol(), new Cost(Math.addExact(cost.shares(), trade.quantity()),
                        cost.total().add(amount), cost.realized()));
            } else {
                if (trade.quantity() > cost.shares()) {
                    throw new IllegalArgumentException("Fill history exceeds available shares of " + trade.symbol());
                }
                BigDecimal soldCost = trade.quantity() == cost.shares() ? cost.total()
                        : cost.total().multiply(quantity).divide(BigDecimal.valueOf(cost.shares()), PRECISION);
                costs.put(trade.symbol(), new Cost(cost.shares() - trade.quantity(), cost.total().subtract(soldCost),
                        cost.realized().add(amount.subtract(soldCost))));
            }
        }

        return costs.entrySet().stream().map(entry -> {
            String symbol = entry.getKey();
            Cost cost = entry.getValue();
            if (cost.shares() == 0) {
                return new Position(symbol, 0, null, null, cost.realized(), BigDecimal.ZERO);
            }
            BigDecimal shares = BigDecimal.valueOf(cost.shares());
            BigDecimal reference = positivePrice(referencePrices, symbol);
            return new Position(symbol, cost.shares(), cost.total().divide(shares, PRECISION), reference,
                    cost.realized(), reference.multiply(shares).subtract(cost.total()));
        }).toList();
    }

    private static BigDecimal positivePrice(Map<String, BigDecimal> prices, String symbol) {
        BigDecimal price = prices.get(symbol);
        if (price == null || price.signum() <= 0) {
            throw new IllegalArgumentException("A positive price is required for " + symbol);
        }
        return price;
    }
}
