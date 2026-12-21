# Exchavion

Exchavion is a Java project for exploring how stock exchanges match orders
and how trading strategies perform with virtual money.

The basic matching engine simulates limit and market orders, partial fills,
and cancellation. The console application prints a setup greeting.
The paper-trading model tracks virtual cash and share positions. The local
dashboard supports market data for personal charting. Exchavion does not
place real trades.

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

## Open the paper-trading dashboard

```sh
mvn compile exec:java -Dexec.mainClass=com.exchavion.paper.PaperDashboard
```

Open [127.0.0.1:8080](http://127.0.0.1:8080). Use the watchlist to switch the
chart, order ticket, and order book between **ABC** and **XYZ**. The chart
shows synthetic candles in three ranges. Point at a candle or use the arrow
keys while the chart is focused to see its open, high, low, and close.

**Positions** shows weighted-average cost, realized P&L from simulated
sales, and unrealized P&L at the same demo quote shown on the chart.
Opening positions have a predefined demo cost. Calculations exclude fees.

For example, buy 15 ABC shares with a $101.50 limit to fill
10 shares immediately and leave 5 open. Cancel the remaining order from
**Open orders** to release its reserved cash.

The dashboard starts with one demo account and seeded liquidity. It runs
in memory, so restarting resets all balances, orders, and fills. To use a
different port, pass it as an argument to `PaperDashboard`.

### View live NSE and BSE market data locally

Generate a read-only [Upstox Analytics Token](https://upstox.com/developer/api-documentation/analytics-token/)
under **Developer Apps → Analytics**. From PowerShell, run the following from
the project root. The first command prompts for the token without echoing it.

```powershell
$env:UPSTOX_ANALYTICS_TOKEN = Read-Host -MaskInput 'Upstox Analytics Token'
mvn compile exec:java '-Dexec.mainClass=com.exchavion.paper.PaperDashboard' '-Dexec.args=8083'
```

Open [NSE & BSE Market Data](http://127.0.0.1:8083/market). Search by company
or ticker, or browse the stock list by exchange. The list shows a snapshot
of the last traded price for each visible page. Select a listing to open
its chart and stream its quote. The chart uses Upstox historical and intraday
candles. If Upstox's daily snapshot shows a newer session, the dashboard can
fill a missing daily candle from that snapshot or supplement missing intraday
sessions with labeled Yahoo Finance candles for the same exchange listing.
The dashboard shows exchange status and the last trade time in IST. When finished, stop
the server and clear the token with `Remove-Item Env:UPSTOX_ANALYTICS_TOKEN`.

Upstox data is for [private use](https://upstox.com/developer/api-documentation/api-usage-policy/).

In Upstox mode, select an NSE or BSE listing to open its **Paper orders**
ticket. It uses one local INR account with ₹25,000 of virtual cash and no
starting positions. A simulated buy uses the best ask and a sell uses the
best bid, up to the displayed quantity. Market remainders cancel and limit
remainders can wait for an eligible quote. Closed markets, a disconnected
stream, or an expired quote block fills. The **Sample quotes** dashboard
continues to provide a separate account and manually published quotes.

### Browse Yahoo Finance without an API token

Start the dashboard without `UPSTOX_ANALYTICS_TOKEN` or `FINCRUX_API_KEY` and open
[Market Data](http://127.0.0.1:8080/market). Search NSE, BSE, and U.S. stocks by
company name or ticker, such as `NVDA`, `RELIANCE.NS`, or `RELIANCE.BO`. Select an
exchange listing to view its last traded price and 1D, 1W, or 1M candlesticks.
The page refreshes the selected quote and chart every minute. BSE quotes are
typically delayed by 15 minutes. The displayed timestamp is the last trade
reported by Yahoo. Indian listings use INR and IST. U.S. listings use USD
and U.S. Eastern Time.

Yahoo Finance uses public, undocumented endpoints which may rate-limit or
change. Place simulated orders in **Sample quotes** using the sample feed.
With a configured Upstox token, the market page uses Upstox.

### Optional Fincrux historical charts

On the [Fincrux Hobby plan](https://fincrux.org/pricing), generate a key under
**Dashboard → API Keys**. Enter it in PowerShell 7 from the project root.

```powershell
$env:FINCRUX_API_KEY = Read-Host -MaskInput 'Fincrux API key'
mvn compile exec:java '-Dexec.mainClass=com.exchavion.paper.PaperDashboard' '-Dexec.args=8083'
```

Open [NSE & BSE Market Data](http://127.0.0.1:8083/market) and search for a
company or ticker. Fincrux supplies daily candles and the dated historical
close. Exchavion does not assign those candles to a specific exchange when
the provider does not identify one. The first search fetches and caches the
company directory. Each new company needs one chart request. Switching
between **1W** and **1M** reuses that history. Hobby allows five API requests
per day, and the cache is held in memory.

If both credentials are set, the dashboard uses Upstox. When you're done,
stop the server and clear the Fincrux key with `Remove-Item Env:FINCRUX_API_KEY`.

## Run tests

```sh
mvn test
```

The JUnit tests cover order validation and lifecycle, price-time priority,
submission and cancellation flows through the public API, and updates to
virtual cash and positions after a fill, and checks for available cash and
shares before order acceptance.

## Use the matching engine

Each `MatchingEngine` instance manages a single instrument in memory.
Submit orders through `submit(order)` to receive an immutable list of
trades in execution order. Use `cancel(orderId)` to cancel a resting order.
See the [matching engine guide](docs/matching-engine.md) for a Java example
and the order handling rules.

## Submit paper orders

Create a `PaperTrading` instance for one symbol or use
`PaperTrading.forSymbols(Set.of("ABC", "XYZ"), openingAccounts)` for several.
Each trader has one `PaperAccount` with shared cash and positions by symbol.
Submit through `trading.submit(order)`
to check resources, match the order, and settle any fills. Read the latest
account snapshot with `trading.account(traderId)`. Use
`trading.tradeHistory(traderId)` to read that trader's settled fills in
settlement order. The history is in memory and each fill appears once per
participating trader, including fills between two orders from the same trader.

- A limit buy needs enough available cash for its limit price times the full
  quantity. A market buy needs enough for all fills currently available up
  to its requested quantity. Any unfilled market quantity is cancelled.
- A sell needs enough available shares of its symbol for its full quantity.
- Open buys reserve cash from the same balance across symbols. Open sells
  reserve shares only for their symbol. Both reserve for the remaining
  quantity.
- Order IDs are unique within a symbol. Use `trading.cancel(symbol, orderId)`
  to release the remaining reservation. The one-argument cancellation method
  is available when the service has a single symbol.

An order that fails the cash or share check raises `IllegalStateException`
before entering the book. These checks and settlement run on one thread.

### Test fills against sample quotes

`QuotedPaperTrading` simulates one trader's orders against supplied bid and
ask snapshots. A buy fills at the ask and a sell at the bid, up to the quote's
available size. An unfilled market remainder is cancelled. A limit remainder
stays open and reserves cash or shares. A fresh, newer quote fills eligible
resting limits by price, then submission order. Repeated or older snapshots
cannot restore consumed size. Quotes expire 60 seconds after their timestamp.
An expired or missing quote blocks market orders while limit orders can wait
for a fresh quote.

For example, with a **₹100 ask for 6 shares**, a market buy for **10** fills
**6 at ₹100** and cancels **4**. A limit buy for **10 at ₹100** leaves **4**
open after the same fill. A later ask of **₹99 for 4 shares** fills that
remainder at **₹99**.

Start the dashboard and open **Sample quotes** in the top navigation. The
session starts with ₹25,000 of shared virtual cash, 20 ABC shares, and 10 XYZ
shares. Switch stocks to see their quotes, positions, orders, and fills.
ABC starts with an ask of ₹100 for 6 shares. To try both examples, publish the initial quote again
after the market order. After placing the limit order, publish a bid of
₹98 and an ask of ₹99 for 4 shares. Check **Open orders** and **Trade
history** as the limit remainder fills. This session has its own balances
and fills and needs no market-data credentials.

To test shared cash, place an ABC buy limit for 250 shares at ₹99. With the
initial quotes and balance, that leaves ₹250 available. On XYZ, a market
buy for 6 shares at the ₹50 ask requires ₹300. Cancel the ABC order to
release the cash, then retry the XYZ buy.

To try expiration, wait for **Stale** beside the current quote and submit
a market order. The page should reject it. Submit a limit order at the ask
and check that it waits under **Open orders**. Click **Publish sample quote**
to publish a fresh snapshot and let the waiting order fill.

To test an outage while the quote is still fresh, click **Disconnect feed**
or **Close market**. Market orders are rejected immediately and limit orders
can wait with their cash or shares reserved. Use **Reconnect feed** and
**Open market** as needed, then publish a new quote before fills can resume.

### Settle fills directly

Create a `PaperLedger` with an opening `PaperAccount` for each trader ID.
For every fill returned by the matching engine, resolve its order IDs to
the original orders and call `ledger.settle(trade, buyOrder, sellOrder)`.
Read the latest account snapshot with `ledger.account(traderId)`.

The ledger settles both sides at the executed price and quantity. If either
account update fails, both balances and positions are preserved. Repeating
a settled fill returns `false`. A fill between orders from the same trader
has zero effect on the account.

Use the ledger from one thread with one matching engine per symbol for its
lifetime. Use `PaperTrading` when order acceptance and reservations are needed.

## Roadmap

1. **Order matching** — Match buy and sell orders by price, then by arrival
   time for orders at the same price.
2. **Paper trading** — Track virtual cash, positions, and simulated trades
   in a web dashboard using market data licensed for that use.
3. **Historical replay** — Replay market events and test strategies against
   historical data.
4. **Simulation and analytics** — Explore alternative market scenarios and
   measure portfolio performance and risk.
