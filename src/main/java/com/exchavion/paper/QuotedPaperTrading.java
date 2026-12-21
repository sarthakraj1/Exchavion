package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderStatus;
import com.exchavion.model.OrderType;
import com.exchavion.model.PaperAccount;
import com.exchavion.model.Trade;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Single-threaded simulation for one trader using explicit bid and ask snapshots. */
public final class QuotedPaperTrading {
    private static final Duration MAX_QUOTE_AGE = Duration.ofSeconds(60);

    public record Level(BigDecimal price, long shares) {
        public Level {
            if (price == null || price.signum() <= 0 || shares <= 0) {
                throw new IllegalArgumentException("Quote price and size must be positive");
            }
        }
    }

    /** A null bid or ask represents an unavailable side. */
    public record Quote(String symbol, Instant timestamp, Level bid, Level ask) {
        public Quote {
            if (symbol == null || symbol.isBlank()) {
                throw new IllegalArgumentException("Quote symbol is required");
            }
            Objects.requireNonNull(timestamp, "timestamp");
            if (bid != null && ask != null && bid.price().compareTo(ask.price()) > 0) {
                throw new IllegalArgumentException("Quote bid cannot exceed its ask");
            }
        }
    }

    record QuoteDepth(Quote quote, long bidShares, long askShares, Duration timeToExpiry) {}
    record OpenOrder(String id, OrderSide side, BigDecimal price, long remaining) {}

    enum QuoteStatus {
        FRESH("Quote is fresh"),
        STALE("Quote is stale"),
        FEED_DISCONNECTED("Feed is disconnected"),
        MARKET_CLOSED("Market is closed"),
        AWAITING_QUOTE("Waiting for a new quote");

        final String description;

        QuoteStatus(String description) {
            this.description = description;
        }
    }

    private record OrderKey(String symbol, String id) {}
    private record MarketState(boolean open, Instant changedAt) {}

    private static final class Liquidity {
        private final Quote quote;
        private long bidShares;
        private long askShares;

        private Liquidity(Quote quote) {
            this.quote = quote;
            bidShares = quote.bid() == null ? 0 : quote.bid().shares();
            askShares = quote.ask() == null ? 0 : quote.ask().shares();
        }

        private long fillQuantity(Order order) {
            boolean buying = order.getSide() == OrderSide.BUY;
            long shares = buying ? askShares : bidShares;
            if (shares == 0) {
                return 0;
            }
            if (order.getType() == OrderType.LIMIT) {
                int comparison = order.getPrice().compareTo(price(order.getSide()));
                if ((buying && comparison < 0) || (!buying && comparison > 0)) {
                    return 0;
                }
            }
            return Math.min(shares, order.getRemainingQuantity());
        }

        private BigDecimal price(OrderSide side) {
            return (side == OrderSide.BUY ? quote.ask() : quote.bid()).price();
        }

        private void consume(OrderSide side, long quantity) {
            if (side == OrderSide.BUY) {
                askShares -= quantity;
            } else {
                bidShares -= quantity;
            }
        }
    }

    private final String traderId;
    private final InstantSource clock;
    private final Map<String, Liquidity> quotes = new HashMap<>();
    private final Map<String, MarketState> markets = new HashMap<>();
    private final Set<OrderKey> accepted = new HashSet<>();
    private final Map<OrderKey, Order> openOrders = new LinkedHashMap<>();
    private final List<PaperLedger.TraderFill> history = new ArrayList<>();
    private PaperAccount account;
    private boolean feedConnected = true;
    private Instant feedChangedAt;

    public QuotedPaperTrading(String traderId, PaperAccount openingAccount) {
        this(traderId, openingAccount, InstantSource.system());
    }

    QuotedPaperTrading(String traderId, PaperAccount openingAccount, InstantSource clock) {
        if (traderId == null || traderId.isBlank()) {
            throw new IllegalArgumentException("Trader ID is required");
        }
        this.traderId = traderId;
        this.clock = Objects.requireNonNull(clock, "clock");
        account = Objects.requireNonNull(openingAccount, "openingAccount");
    }

    public PaperAccount account() {
        return account;
    }

    public List<Trade> tradeHistory() {
        return history.stream().map(PaperLedger.TraderFill::trade).toList();
    }

    List<PaperLedger.TraderFill> fills() {
        return List.copyOf(history);
    }

    List<OpenOrder> openOrders(String symbol) {
        return openOrders.values().stream().filter(order -> order.getSymbol().equals(symbol))
                .map(order -> new OpenOrder(order.getOrderId(), order.getSide(), order.getPrice(),
                        order.getRemainingQuantity())).toList();
    }

    QuoteDepth quoteDepth(String symbol) {
        Liquidity liquidity = quotes.get(symbol);
        return liquidity == null ? null : new QuoteDepth(liquidity.quote, liquidity.bidShares,
                liquidity.askShares, timeToExpiry(liquidity.quote));
    }

    public void setFeedConnected(boolean connected) {
        if (feedConnected != connected) {
            feedConnected = connected;
            feedChangedAt = clock.instant();
        }
    }

    public void setMarketOpen(String symbol, boolean open) {
        if (marketOpen(symbol) != open) {
            markets.put(symbol, new MarketState(open, clock.instant()));
        }
    }

    boolean feedConnected() {
        return feedConnected;
    }

    boolean marketOpen(String symbol) {
        MarketState market = markets.get(symbol);
        return market == null || market.open();
    }

    QuoteStatus quoteStatus(String symbol) {
        Liquidity liquidity = quotes.get(symbol);
        return quoteStatus(symbol, liquidity == null ? null : liquidity.quote);
    }

    private QuoteStatus quoteStatus(String symbol, Quote quote) {
        if (!feedConnected) {
            return QuoteStatus.FEED_DISCONNECTED;
        }
        MarketState market = markets.get(symbol);
        if (market != null && !market.open()) {
            return QuoteStatus.MARKET_CLOSED;
        }
        // A quote from before either recovery cannot restore executable liquidity.
        if (quote == null || (feedChangedAt != null && !quote.timestamp().isAfter(feedChangedAt))
                || (market != null && !quote.timestamp().isAfter(market.changedAt()))) {
            return QuoteStatus.AWAITING_QUOTE;
        }
        return timeToExpiry(quote).isZero() ? QuoteStatus.STALE : QuoteStatus.FRESH;
    }

    public BigDecimal availableCash() {
        BigDecimal available = account.cash();
        for (Order order : openOrders.values()) {
            if (order.getSide() == OrderSide.BUY) {
                available = available.subtract(value(order.getPrice(), order.getRemainingQuantity()));
            }
        }
        return available;
    }

    /** Uses each fresh, newer snapshot once and fills resting limits by price, then submission order. */
    public List<Trade> updateQuote(Quote quote) {
        return updateQuote(quote, false);
    }

    void updateStreamingQuote(Quote quote) {
        updateQuote(quote, true);
    }

    private List<Trade> updateQuote(Quote quote, boolean retainConsumedSize) {
        Liquidity previous = quotes.get(quote.symbol());
        if (quoteStatus(quote.symbol(), quote) != QuoteStatus.FRESH
                || (previous != null && !quote.timestamp().isAfter(previous.quote.timestamp()))) {
            return List.of();
        }
        var liquidity = new Liquidity(quote);
        if (retainConsumedSize && previous != null && quoteStatus(quote.symbol(), previous.quote) != QuoteStatus.AWAITING_QUOTE) {
            if (Objects.equals(quote.bid(), previous.quote.bid())) liquidity.bidShares = previous.bidShares;
            if (Objects.equals(quote.ask(), previous.quote.ask())) liquidity.askShares = previous.askShares;
        }
        quotes.put(quote.symbol(), liquidity);
        List<Trade> fills = new ArrayList<>();
        for (OrderSide side : OrderSide.values()) {
            Comparator<BigDecimal> pricePriority = side == OrderSide.BUY
                    ? Comparator.reverseOrder() : Comparator.naturalOrder();
            var candidates = openOrders.values().stream()
                    .filter(order -> order.getSymbol().equals(quote.symbol()) && order.getSide() == side)
                    .sorted(Comparator.comparing(Order::getPrice, pricePriority))
                    .toList();
            for (Order order : candidates) {
                long quantity = liquidity.fillQuantity(order);
                if (quantity == 0) {
                    break;
                }
                fills.add(fill(order, liquidity, quantity));
                if (!order.isOpen()) {
                    openOrders.remove(key(order));
                }
            }
        }
        return List.copyOf(fills);
    }

    /** Market orders need a fresh quote. Limit orders can reserve resources and wait for one. */
    public List<Trade> submit(Order order) {
        if (order.getStatus() != OrderStatus.NEW || !traderId.equals(order.getTraderId())) {
            throw new IllegalArgumentException("Expected a new order for " + traderId);
        }
        OrderKey key = key(order);
        if (accepted.contains(key)) {
            throw new IllegalArgumentException("Duplicate order ID: " + order.getOrderId());
        }
        QuoteStatus status = quoteStatus(order.getSymbol());
        Liquidity liquidity = status == QuoteStatus.FRESH ? quotes.get(order.getSymbol()) : null;
        if (liquidity == null && order.getType() == OrderType.MARKET) {
            String reason = switch (status) {
                case FEED_DISCONNECTED, MARKET_CLOSED -> ". " + status.description;
                default -> "";
            };
            throw new IllegalStateException("No fresh quote for " + order.getSymbol() + reason);
        }
        long fillQuantity = liquidity == null ? 0 : liquidity.fillQuantity(order);
        checkResources(order, liquidity, fillQuantity);
        accepted.add(key);

        List<Trade> fills = fillQuantity == 0 ? List.of() : List.of(fill(order, liquidity, fillQuantity));
        if (order.isOpen()) {
            if (order.getType() == OrderType.LIMIT) {
                openOrders.put(key, order);
            } else {
                order.cancel();
            }
        }
        return fills;
    }

    private Duration timeToExpiry(Quote quote) {
        Duration age = Duration.between(quote.timestamp(), clock.instant());
        return age.isNegative() || age.compareTo(MAX_QUOTE_AGE) >= 0 ? Duration.ZERO : MAX_QUOTE_AGE.minus(age);
    }

    public boolean cancel(String symbol, String orderId) {
        Order order = openOrders.remove(new OrderKey(symbol, orderId));
        if (order == null) {
            return false;
        }
        order.cancel();
        return true;
    }

    private void checkResources(Order incoming, Liquidity liquidity, long fillQuantity) {
        String symbol = incoming.getSymbol();
        long holdings = account.shares(symbol);
        boolean buying = incoming.getSide() == OrderSide.BUY;
        long shareCapacity = buying ? Long.MAX_VALUE - holdings : holdings;
        for (Order resting : openOrders.values()) {
            if (resting.getSide() == incoming.getSide() && resting.getSymbol().equals(symbol)) {
                shareCapacity -= resting.getRemainingQuantity();
            }
        }
        boolean limit = incoming.getType() == OrderType.LIMIT;
        if (!buying) {
            if (incoming.getQuantity() > shareCapacity) {
                throw new IllegalStateException("Insufficient available shares of " + symbol);
            }
            return;
        }
        long quantity = limit ? incoming.getQuantity() : fillQuantity;
        if (quantity > shareCapacity) {
            throw new IllegalStateException("Share position capacity exceeded for " + symbol);
        }
        if (quantity > 0) {
            BigDecimal price = limit ? incoming.getPrice() : liquidity.price(OrderSide.BUY);
            if (availableCash().compareTo(value(price, quantity)) < 0) {
                throw new IllegalStateException("Insufficient available cash");
            }
        }
    }

    private Trade fill(Order order, Liquidity liquidity, long quantity) {
        boolean buying = order.getSide() == OrderSide.BUY;
        String quoteId = "quote:" + liquidity.quote.timestamp() + ":" + (buying ? "ask" : "bid");
        Trade trade = new Trade(order.getSymbol(), buying ? order.getOrderId() : quoteId,
                buying ? quoteId : order.getOrderId(), liquidity.price(order.getSide()), quantity);
        PaperAccount after = account.applyTrade(trade, order.getSide());
        order.fill(quantity);
        liquidity.consume(order.getSide(), quantity);
        account = after;
        history.add(new PaperLedger.TraderFill(trade, Set.of(order.getSide())));
        return trade;
    }

    private static OrderKey key(Order order) {
        return new OrderKey(order.getSymbol(), order.getOrderId());
    }

    private static BigDecimal value(BigDecimal price, long quantity) {
        return price.multiply(BigDecimal.valueOf(quantity));
    }
}
