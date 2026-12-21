"use strict";

const marketMode = document.querySelector("[data-market-mode]").dataset.marketMode;
const historicalOnly = marketMode === "fincrux";
const yahoo = marketMode === "yahoo";
const streaming = marketMode === "upstox";
const searchForm = document.querySelector("#instrument-search");
const searchMessage = document.querySelector("#market-search-message");
const results = document.querySelector("#instrument-results");
const stockQuery = document.querySelector("#stock-query");
const stockExchange = document.querySelector("#market-exchange");
const stockPages = document.querySelector("#market-pages");
const previousStocks = document.querySelector("#stocks-previous");
const nextStocks = document.querySelector("#stocks-next");
const quoteStatus = document.querySelector("#market-status");
const chartStatus = document.querySelector("#chart-status");
const heading = document.querySelector("#live-chart-heading");
const price = document.querySelector("#chart-price");
const change = document.querySelector("#chart-change");
const rangeButtons = [...document.querySelectorAll("[data-range]")];
const currency = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR" });
const usd = new Intl.NumberFormat("en-US", { style: "currency", currency: "USD" });
const indiaZone = "Asia/Kolkata";
const usZone = "America/New_York";
const indiaTime = new Intl.DateTimeFormat("en-IN", {
    timeZone: indiaZone, day: "numeric", month: "short", hour: "2-digit", minute: "2-digit", second: "2-digit"
});
const usTime = new Intl.DateTimeFormat("en-US", {
    timeZone: usZone, day: "numeric", month: "short", hour: "2-digit", minute: "2-digit", second: "2-digit"
});
const sessionDate = new Intl.DateTimeFormat("en-IN", {
    timeZone: "Asia/Kolkata", day: "numeric", month: "short", year: "numeric"
});
const canvas = document.querySelector("#price-chart");
const chart = new PriceChart(canvas, document.querySelector("#chart-detail"), currency, indiaZone);
const ranges = {
    "1D": { axis: "time", label: "15-minute candles", minutes: 15 },
    "1W": { axis: "week", label: "Hourly candles", minutes: 60 },
    "1M": { axis: "day", label: "Daily candles" }
};
let selected;
let range = historicalOnly ? "1M" : "1D";
let bars;
let chartDay;
let chartStatusBase;
let chartRequest;
let quoteTimer;
let quoteRequest;
let displayedTradeTime;
let searchRequest;
let latestQuote;
let stockPage;
let stockTerm = "";
let pagePriceTimer;

async function getData(path, parameters, signal) {
    const query = new URLSearchParams(parameters);
    const response = await fetch(`/market/${path}?${query}`, { signal });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error ?? "Market data unavailable.");
    return data;
}

async function search(term, offset = 0) {
    searchRequest?.abort();
    clearTimeout(pagePriceTimer);
    const request = new AbortController();
    searchRequest = request;
    searchMessage.textContent = yahoo ? "Searching NSE, BSE, and U.S. stocks…" : "Searching NSE and BSE…";
    try {
        const response = streaming
            ? await getData("catalog", { q: term, exchange: stockExchange.value, offset }, request.signal)
            : await getData("instruments", { q: term }, request.signal);
        if (searchRequest !== request) return;
        const matches = streaming ? response.instruments : response;
        searchMessage.textContent = matches.length ? "" : "No matching stocks.";
        if (streaming) {
            stockPage = response;
            stockTerm = term;
            const end = response.offset + matches.length;
            if (matches.length) searchMessage.textContent = `${response.offset + 1}–${end} of ${response.total} listings`;
            stockPages.hidden = response.total <= response.pageSize;
            previousStocks.disabled = response.offset === 0;
            nextStocks.disabled = end >= response.total;
        }
        results.replaceChildren();
        results.scrollTop = 0;
        const rowPrices = new Map();
        for (const instrument of matches) {
            const item = document.createElement("li");
            const button = document.createElement("button");
            button.type = "button";
            button.setAttribute("aria-pressed", String(selected?.key === instrument.key));
            const ticker = document.createElement("strong");
            ticker.textContent = instrumentLabel(instrument);
            const name = document.createElement("small");
            name.textContent = instrument.name;
            button.append(ticker, name);
            if (streaming) {
                const lastPrice = document.createElement("span");
                lastPrice.className = "stock-row-price";
                button.append(lastPrice);
                rowPrices.set(instrument.key, lastPrice);
            }
            button.addEventListener("click", () => selectInstrument(instrument, button));
            item.append(button);
            results.append(item);
        }
        if (rowPrices.size) refreshPagePrices(request, rowPrices);
        if (!streaming && !selected && matches.length) selectInstrument(matches[0], results.querySelector("button"));
    } catch (error) {
        if (!request.signal.aborted) searchMessage.textContent = error.message;
    }
}

async function refreshPagePrices(request, rowPrices) {
    try {
        if (document.hidden) return;
        const prices = await getData("prices", { keys: [...rowPrices.keys()].join(",") }, request.signal);
        if (searchRequest !== request) return;
        for (const [key, label] of rowPrices) {
            label.textContent = prices[key] == null ? "" : currency.format(prices[key]);
        }
    } catch (error) {
        if (!request.signal.aborted) {
            for (const label of rowPrices.values()) label.textContent = "";
        }
    } finally {
        if (!request.signal.aborted && searchRequest === request) {
            pagePriceTimer = setTimeout(() => refreshPagePrices(request, rowPrices), 30_000);
        }
    }
}

function instrumentLabel(instrument) {
    return instrument.exchange ? `${instrument.symbol} · ${instrument.exchange}` : instrument.symbol;
}

function selectInstrument(instrument, button) {
    quoteRequest?.abort();
    clearTimeout(quoteTimer);
    selected = instrument;
    for (const result of results.querySelectorAll("button")) {
        result.setAttribute("aria-pressed", String(result === button));
    }
    heading.textContent = instrumentLabel(instrument);
    canvas.setAttribute("aria-label", `${instrumentLabel(instrument)} candlestick chart`);
    price.textContent = "";
    change.textContent = "";
    quoteStatus.textContent = historicalOnly ? "Fincrux · Historical daily prices"
        : yahoo ? "Yahoo Finance · Loading quote…" : "Upstox · Connecting…";
    latestQuote = null;
    if (streaming) selectPaperStock(instrument);
    loadChart();
    if (streaming) pollQuote(instrument);
}

async function loadChart(refresh = false) {
    chartRequest?.abort();
    if (yahoo) clearTimeout(quoteTimer);
    const request = new AbortController();
    chartRequest = request;
    const instrument = selected;
    const axis = historicalOnly ? "day" : ranges[range].axis;
    if (!refresh) {
        bars = null;
        chartStatusBase = "";
        displayedTradeTime = null;
        chart.setSeries([], axis);
        chartStatus.textContent = "Loading candles…";
    }
    try {
        const history = await getData("chart", { key: instrument.key, range }, request.signal);
        if (chartRequest !== request) return;
        if (historicalOnly) {
            showHistory(history);
            return;
        }
        bars = history.candles;
        chartDay = history.sessionDate;
        const inUsd = yahoo && history.quote.currency === "USD";
        const marketTime = inUsd ? "USD · ET" : "IST";
        if (yahoo) chart.setFormatting(inUsd ? usd : currency, inUsd ? usZone : indiaZone);
        chartStatusBase = bars.length
            ? `${ranges[range].label} · ${marketTime}${range === "1D" && chartDay ? " · Session " + chartDay : ""}`
            : "No candles for this range.";
        if (history.yahooFallback) chartStatusBase += " · Recent candles from Yahoo Finance";
        showChartStatus();
        chart.setSeries(bars, axis, !refresh);
        if (yahoo) showYahooQuote(instrument, history.quote);
        else if (latestQuote) updateCandle(latestQuote);
    } catch (error) {
        if (!request.signal.aborted) {
            chartStatus.textContent = error.message;
            if (yahoo && !price.textContent) quoteStatus.textContent = "Yahoo Finance · Quote unavailable";
        }
    } finally {
        if (yahoo && !request.signal.aborted && chartRequest === request) {
            quoteTimer = setTimeout(() => loadChart(true), 60_000);
        }
    }
}

function showYahooQuote(instrument, quote) {
    const inUsd = quote.currency === "USD";
    const time = inUsd ? usTime : indiaTime;
    const stamp = quote.lastTradeTime
        ? ` · Last trade ${time.format(quote.lastTradeTime)} ${inUsd ? "ET" : "IST"}` : "";
    const delay = instrument.exchange === "BSE" ? " · Typically delayed 15 min" : "";
    const availability = quote.price == null ? " · Quote unavailable" : "";
    quoteStatus.textContent = `Yahoo Finance${delay}${availability}${stamp}`;
    price.textContent = quote.price == null ? "" : (inUsd ? usd : currency).format(quote.price);
    showChange(quote.changePercent);
}

function showHistory(history) {
    const count = range === "1W" ? 5 : 22;
    const candles = history.candles.slice(-count);
    const latest = candles.at(-1);
    chartStatus.textContent = latest
        ? `Daily candles · ${candles.length} trading sessions`
        : "Fincrux has no daily candles for this company.";
    price.textContent = latest ? currency.format(latest.close) : "";
    quoteStatus.textContent = latest
        ? `Fincrux · Historical close · ${sessionDate.format(latest.timestamp)}`
        : "Fincrux · Historical daily prices";
    chart.setSeries(candles, "day");
}

async function pollQuote(instrument) {
    if (selected !== instrument) return;
    const request = new AbortController();
    quoteRequest = request;
    try {
        const quote = await getData("quote", { key: instrument.key }, request.signal);
        if (request.signal.aborted || selected !== instrument) return;
        latestQuote = quote;
        showQuote(quote);
        if (quote.paper) showPaperAccount(quote.paper);
        updateCandle(quote);
        showChartStatus();
    } catch (error) {
        if (!request.signal.aborted) quoteStatus.textContent = error.message;
    } finally {
        if (!request.signal.aborted && selected === instrument) {
            quoteTimer = setTimeout(() => pollQuote(instrument), 1200);
        }
    }
}

const paperPanel = document.querySelector("#live-paper");
const paperForm = document.querySelector("#live-paper-order");
const paperMessage = document.querySelector("#live-paper-message");
const paperStatus = document.querySelector("#live-paper-status");
const paperLimit = document.querySelector("#live-paper-limit");
const paperOrders = document.querySelector("#live-paper-open");
const paperFills = document.querySelector("#live-paper-fills");
let paperBusy = false;

function selectPaperStock(instrument) {
    paperPanel.hidden = false;
    document.querySelector("#live-paper-symbol").textContent = instrumentLabel(instrument);
    paperMessage.textContent = "";
    showPaperAccount({status: "Waiting for a quote", orders: [], fills: []});
}

function showPaperAccount(snapshot) {
    const depth = (label, level) => level ? `${label} ${currency.format(level.price)} × ${level.shares}` : `${label} —`;
    paperStatus.textContent = `${snapshot.status} · ${depth("Bid", snapshot.bid)} · ${depth("Ask", snapshot.ask)}`;
    document.querySelector("#live-paper-cash").textContent = snapshot.cash == null ? "—" : currency.format(snapshot.cash);
    document.querySelector("#live-paper-available").textContent = snapshot.available == null ? "—" : currency.format(snapshot.available);
    document.querySelector("#live-paper-shares").textContent = snapshot.shares ?? "—";
    renderPaperRows(paperOrders, snapshot.orders, true);
    renderPaperRows(paperFills, snapshot.fills, false);
}

function renderPaperRows(table, entries, cancellable) {
    const signature = JSON.stringify([selected.key, entries]);
    if (table.dataset.entries === signature) return;
    table.dataset.entries = signature;
    table.replaceChildren();
    if (!entries.length) {
        const cell = table.insertRow().insertCell();
        cell.colSpan = cancellable ? 5 : 4;
        cell.textContent = cancellable ? "No open orders" : "No fills yet";
    }
    for (const entry of entries) {
        const row = table.insertRow();
        for (const value of [entry.id ?? entry.orderId, entry.side, currency.format(entry.price),
            entry.remaining ?? entry.quantity]) {
            row.insertCell().textContent = value;
        }
        if (cancellable) {
            const cancel = document.createElement("button");
            cancel.className = "cancel";
            cancel.textContent = "Cancel";
            const key = selected.key;
            cancel.addEventListener("click", () => sendPaperOrder(key, "cancel", {id: entry.id}));
            row.insertCell().append(cancel);
        }
    }
}

async function sendPaperOrder(key, action, fields) {
    if (paperBusy) return;
    paperBusy = true;
    paperForm.querySelector("button[type=submit]").disabled = true;
    try {
        const body = new URLSearchParams({...fields, symbol: key, token: paperForm.elements.token.value});
        const response = await fetch(`/market/paper/${action}`, {method: "POST", body});
        const result = await response.json();
        if (selected?.key === key) {
            paperMessage.textContent = result.notice ?? result.error ?? "The paper order could not be processed.";
        }
    } catch {
        if (selected?.key === key) paperMessage.textContent = "Check the order list before retrying.";
    } finally {
        paperBusy = false;
        paperForm.querySelector("button[type=submit]").disabled = false;
    }
}

paperForm.elements.type.addEventListener("change", () => {
    const limit = paperForm.elements.type.value === "LIMIT";
    paperLimit.hidden = !limit;
    paperForm.elements.price.required = limit;
});
paperForm.addEventListener("submit", event => {
    event.preventDefault();
    if (streaming && selected) sendPaperOrder(selected.key, "orders", Object.fromEntries(new FormData(paperForm)));
});

function showQuote(quote) {
    const live = quote.connected && quote.status === "NORMAL_OPEN";
    let status = quote.message || "Waiting for market status";
    if (live) {
        status = quote.price == null ? "Waiting for live quote" : "Live";
    } else if (quote.connected && quote.status !== "UNKNOWN") {
        status = quote.status === "NORMAL_CLOSE" ? "Market closed" : quote.status.replaceAll("_", " ").toLowerCase();
    }
    const stamp = quote.lastTradeTime ? ` · Last trade ${indiaTime.format(quote.lastTradeTime)} IST` : "";
    quoteStatus.textContent = `Upstox · ${status}${stamp}`;
    if (quote.price != null) {
        price.textContent = currency.format(quote.price);
        if (quote.previousClose > 0) {
            showChange((quote.price / quote.previousClose - 1) * 100);
        }
    }
}

function showChange(percent) {
    change.textContent = Number.isFinite(percent) ? `${percent >= 0 ? "+" : ""}${percent.toFixed(2)}%` : "";
    change.classList.toggle("buy", percent >= 0);
    change.classList.toggle("sell", percent < 0);
}

function indianSession(timestamp) {
    return new Date(timestamp + 330 * 60_000).toISOString().slice(0, 10);
}

function showChartStatus() {
    if (!chartStatusBase) return;
    const tradeTime = latestQuote?.lastTradeTime;
    const behind = streaming && tradeTime && (!chartDay || indianSession(tradeTime) > chartDay);
    const note = behind ? ` · Candles for ${indianSession(tradeTime)} are unavailable` : "";
    chartStatus.textContent = chartStatusBase + note;
}

function updateCandle(quote) {
    if (!bars || !quote.connected || quote.status !== "NORMAL_OPEN" || quote.price == null || !quote.lastTradeTime
            || quote.lastTradeTime === displayedTradeTime) return;
    const indiaDate = indianSession(quote.lastTradeTime);
    const midnight = Date.parse(`${indiaDate}T00:00:00+05:30`);
    const open = midnight + (9 * 60 + 15) * 60_000;
    const period = ranges[range].minutes * 60_000;
    const timestamp = range === "1M" ? midnight : open + Math.floor((quote.lastTradeTime - open) / period) * period;
    if (range === "1D" && chartDay !== indiaDate) {
        if (chartDay && indiaDate < chartDay) return;
        bars = [];
        chartStatusBase = `15-minute candles · IST · Session ${indiaDate}`;
    }
    const last = bars.at(-1);
    if (last && timestamp < last.timestamp) return;
    if (last && timestamp === last.timestamp) {
        last.high = Math.max(last.high, quote.price);
        last.low = Math.min(last.low, quote.price);
        last.close = quote.price;
    } else {
        bars.push({ timestamp, open: quote.price, high: quote.price, low: quote.price, close: quote.price });
    }
    displayedTradeTime = quote.lastTradeTime;
    if (!chartDay || indiaDate > chartDay) chartDay = indiaDate;
    chart.setSeries(bars, ranges[range].axis, false);
}

for (const button of rangeButtons) {
    button.hidden = historicalOnly && button.dataset.range === "1D";
    button.setAttribute("aria-pressed", String(button.dataset.range === range));
    button.addEventListener("click", () => {
        if (range === button.dataset.range) return;
        range = button.dataset.range;
        for (const choice of rangeButtons) choice.setAttribute("aria-pressed", String(choice === button));
        if (selected) loadChart();
    });
}

searchForm.addEventListener("submit", event => {
    event.preventDefault();
    search(stockQuery.value);
});
if (streaming) {
    document.querySelector("#market-exchange-label").hidden = false;
    stockQuery.value = "";
    stockQuery.required = false;
    stockExchange.addEventListener("change", () => search(stockQuery.value));
    previousStocks.addEventListener("click", () => search(stockTerm, stockPage.offset - stockPage.pageSize));
    nextStocks.addEventListener("click", () => search(stockTerm, stockPage.offset + stockPage.pageSize));
    search("");
} else if (yahoo) {
    search(stockQuery.value);
} else if (historicalOnly) {
    quoteStatus.textContent = "Fincrux · Historical daily prices";
} else {
    document.querySelector("#market-setup").hidden = false;
    for (const input of searchForm.elements) input.disabled = true;
    for (const button of rangeButtons) button.disabled = true;
}
