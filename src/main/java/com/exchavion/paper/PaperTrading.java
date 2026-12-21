package com.exchavion.paper;

import com.exchavion.engine.MatchingEngine;
import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderStatus;
import com.exchavion.model.OrderType;
import com.exchavion.model.PaperAccount;
import com.exchavion.model.Trade;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Accepts and settles paper orders against one shared ledger on one thread. */
public final class PaperTrading {
    public record OpenOrder(String id, String symbol, OrderSide side, BigDecimal price, long remaining) {}
    public record PriceLevel(BigDecimal price, BigInteger shares) {}

    private record Market(MatchingEngine engine, Map<String, Order> restingOrders) {}

    private final Map<String, Market> markets;
    private final PaperLedger ledger;

    public PaperTrading(String symbol, Map<String, PaperAccount> openingAccounts) {
        this(Map.of(symbol, new Market(new MatchingEngine(symbol), new HashMap<>())), openingAccounts);
    }

    /** Creates one order book per symbol, with shared accounts across all books. */
    public static PaperTrading forSymbols(Set<String> symbols, Map<String, PaperAccount> openingAccounts) {
        if (symbols.isEmpty()) {
            throw new IllegalArgumentException("At least one symbol is required");
        }
        Map<String, Market> markets = new HashMap<>();
        for (String symbol : symbols) {
            markets.put(symbol, new Market(new MatchingEngine(symbol), new HashMap<>()));
        }
        return new PaperTrading(markets, openingAccounts);
    }

    private PaperTrading(Map<String, Market> markets, Map<String, PaperAccount> openingAccounts) {
        this.markets = Map.copyOf(markets);
        ledger = new PaperLedger(openingAccounts);
    }

    public PaperAccount account(String traderId) {
        return ledger.account(traderId);
    }

    public List<Trade> tradeHistory(String traderId) {
        return ledger.tradeHistory(traderId);
    }

    public List<PaperLedger.TraderFill> fills(String traderId) {
        return ledger.fills(traderId);
    }

    public List<OpenOrder> openOrders(String traderId) {
        account(traderId);
        return markets.values().stream()
                .flatMap(market -> market.restingOrders().values().stream())
                .filter(order -> traderId.equals(order.getTraderId()))
                .map(order -> new OpenOrder(order.getOrderId(), order.getSymbol(), order.getSide(),
                        order.getPrice(), order.getRemainingQuantity()))
                .sorted(Comparator.comparing(OpenOrder::symbol).thenComparing(OpenOrder::id))
                .toList();
    }

    public BigDecimal reservedCash(String traderId) {
        account(traderId);
        return markets.values().stream()
                .flatMap(market -> market.restingOrders().values().stream())
                .filter(order -> order.getSide() == OrderSide.BUY && traderId.equals(order.getTraderId()))
                .map(order -> value(order.getPrice(), order.getRemainingQuantity()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public List<PriceLevel> depth(String symbol, OrderSide side) {
        Comparator<BigDecimal> priority = side == OrderSide.BUY
                ? Comparator.reverseOrder() : Comparator.naturalOrder();
        Map<BigDecimal, BigInteger> levels = new TreeMap<>(priority);
        for (Order order : market(symbol).restingOrders().values()) {
            if (order.getSide() == side) {
                levels.merge(order.getPrice(), BigInteger.valueOf(order.getRemainingQuantity()), BigInteger::add);
            }
        }
        return levels.entrySet().stream().map(level -> new PriceLevel(level.getKey(), level.getValue())).toList();
    }

    /**
     * Checks available resources before accepting an order and settles its fills.
     * After acceptance, use this service to change the order's lifecycle.
     */
    public List<Trade> submit(Order incoming) {
        Market market = market(incoming.getSymbol());
        if (incoming.getStatus() != OrderStatus.NEW) {
            throw new IllegalArgumentException("Expected a new order for " + incoming.getSymbol());
        }
        checkAvailableResources(incoming, market);

        Map<String, Order> restingOrders = market.restingOrders();
        List<Trade> fills = market.engine().submit(incoming);
        for (Trade trade : fills) {
            Order buy = incoming.getSide() == OrderSide.BUY ? incoming : restingOrders.get(trade.buyOrderId());
            Order sell = incoming.getSide() == OrderSide.SELL ? incoming : restingOrders.get(trade.sellOrderId());
            ledger.settle(trade, buy, sell);
            if (!buy.isOpen()) {
                restingOrders.remove(buy.getOrderId());
            }
            if (!sell.isOpen()) {
                restingOrders.remove(sell.getOrderId());
            }
        }
        if (incoming.isOpen()) {
            restingOrders.put(incoming.getOrderId(), incoming);
        }
        return fills;
    }

    public boolean cancel(String orderId) {
        if (markets.size() != 1) {
            throw new IllegalStateException("Specify a symbol when cancelling in a multi-symbol service");
        }
        return cancel(markets.keySet().iterator().next(), orderId);
    }

    public boolean cancel(String symbol, String orderId) {
        Market market = market(symbol);
        if (!market.engine().cancel(orderId)) {
            return false;
        }
        market.restingOrders().remove(orderId);
        return true;
    }

    private Market market(String symbol) {
        Market market = markets.get(symbol);
        if (market == null) {
            throw new IllegalArgumentException("Unknown paper trading symbol: " + symbol);
        }
        return market;
    }

    private void checkAvailableResources(Order incoming, Market market) {
        String symbol = incoming.getSymbol();
        PaperAccount account = account(incoming.getTraderId());
        long quantity = incoming.getQuantity();
        if (incoming.getSide() == OrderSide.SELL) {
            long availableShares = account.shares(symbol);
            for (Order resting : market.restingOrders().values()) {
                if (resting.getSide() == OrderSide.SELL && resting.getTraderId().equals(incoming.getTraderId())) {
                    availableShares -= resting.getRemainingQuantity();
                }
            }
            if (quantity > availableShares) {
                throw new IllegalStateException("Insufficient available shares of " + symbol);
            }
            return;
        }

        BigDecimal requiredCash;
        if (incoming.getType() == OrderType.LIMIT) {
            requiredCash = value(incoming.getPrice(), quantity);
        } else {
            requiredCash = BigDecimal.ZERO;
            quantity = 0;
            for (Trade fill : market.engine().preview(incoming)) {
                requiredCash = requiredCash.add(value(fill.price(), fill.quantity()));
                quantity += fill.quantity();
            }
        }

        BigDecimal availableCash = account.cash().subtract(reservedCash(incoming.getTraderId()));
        long availableBuyCapacity = Long.MAX_VALUE - account.shares(symbol);
        for (Order resting : market.restingOrders().values()) {
            if (resting.getSide() == OrderSide.BUY && resting.getTraderId().equals(incoming.getTraderId())) {
                availableBuyCapacity -= resting.getRemainingQuantity();
            }
        }
        if (availableCash.compareTo(requiredCash) < 0) {
            throw new IllegalStateException("Insufficient available cash");
        }
        if (quantity > availableBuyCapacity) {
            throw new IllegalStateException("Share position capacity exceeded for " + symbol);
        }
    }

    private static BigDecimal value(BigDecimal price, long quantity) {
        return price.multiply(BigDecimal.valueOf(quantity));
    }
}
