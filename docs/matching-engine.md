# Basic matching engine

`MatchingEngine` holds one in-memory order book for one symbol. Interact with
each engine from one thread. After an order is accepted, read its status and
quantities from the original `Order` and use the engine for state changes.

## Example

```java
import com.exchavion.engine.MatchingEngine;
import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderType;
import com.exchavion.model.Trade;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

MatchingEngine engine = new MatchingEngine("ABC");
Instant timestamp = Instant.EPOCH;
Order ask = new Order("S1", "seller", "ABC", OrderSide.SELL,
        OrderType.LIMIT, new BigDecimal("100.00"), 50, timestamp);
Order bid = new Order("B1", "buyer", "ABC", OrderSide.BUY,
        OrderType.LIMIT, new BigDecimal("105.00"), 30, timestamp);

engine.submit(ask);
List<Trade> trades = engine.submit(bid);
Trade trade = trades.getFirst(); // 30 shares at 100.00
engine.cancel("S1");            // Cancels the remaining 20 shares
```

## Order handling

| Situation | Engine behavior |
| --- | --- |
| Several orders can trade | The lowest ask or highest bid wins. At the same price, the earliest accepted order wins. |
| Orders execute | Each execution uses the resting order's price and the smaller of the two remaining quantities. |
| A limit order has shares left | The remainder rests at its limit price. A partially filled resting order retains its priority. |
| A market order runs out of liquidity | The engine cancels the remaining shares and preserves all fills already made. |
| `cancel(orderId)` finds an open resting order | The engine cancels the unfilled shares and returns `true`. Missing or closed orders return `false`. |

`submit(order)` accepts new orders for the engine's symbol. Each order ID is
unique for the lifetime of that engine instance, including after a fill or
cancellation. The returned list contains immutable trade records in execution
order and may be empty.
