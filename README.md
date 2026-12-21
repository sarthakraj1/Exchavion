# Exchavion

Exchavion is a Java project for exploring how stock exchanges match orders
and how trading strategies perform with virtual money.

The basic matching engine simulates limit and market orders, partial fills,
and cancellation. The console application prints a setup greeting.
The paper-trading model tracks virtual cash and share positions. Market data
integration is planned. Exchavion does not place real trades.

## Run locally

Install a Java Development Kit (JDK) 21 or later and Apache Maven 3.9 or
later. Ensure `java` and `mvn` are on your PATH.
Tested with Oracle JDK 27 and Maven 3.9.16 on Windows, targeting Java 21.

From the project root (the folder containing this README), run:

```sh
mvn compile
java -cp target/classes com.exchavion.Exchavion
```

Expected output:

```text
Welcome to Exchavion!
```

Maven writes generated files to `target/`, which Git ignores.

## Run tests

```sh
mvn test
```

The JUnit tests cover order validation and lifecycle, price-time priority,
submission and cancellation flows through the public API, and updates to
virtual cash and positions after a fill.

## Use the matching engine

Each `MatchingEngine` instance manages a single instrument in memory.
Submit orders through `submit(order)` to receive an immutable list of
trades in execution order. Use `cancel(orderId)` to cancel a resting order.
See the [matching engine guide](docs/matching-engine.md) for a Java example
and the order handling rules.

## Settle paper trades

Create a `PaperLedger` with an opening `PaperAccount` for each trader ID.
For every fill returned by the matching engine, resolve its order IDs to
the original orders and call `ledger.settle(trade, buyOrder, sellOrder)`.
Read the latest account snapshot with `ledger.account(traderId)`.

The ledger settles both sides at the executed price and quantity. If either
account update fails, both balances and positions are preserved. Repeating
a settled fill returns `false`. A fill between orders from the same trader
has zero effect on the account.

Use the ledger from one thread with one matching engine per symbol for its
lifetime. Settlement runs after matching. Order acceptance and reservation
of cash and shares are separate from settlement.

## Roadmap

1. **Order matching** — Match buy and sell orders by price, then by arrival
   time for orders at the same price.
2. **Paper trading** — Track virtual cash, positions, and simulated trades
   in a web dashboard using market data licensed for that use.
3. **Historical replay** — Replay market events and test strategies against
   historical data.
4. **Simulation and analytics** — Explore alternative market scenarios and
   measure portfolio performance and risk.
