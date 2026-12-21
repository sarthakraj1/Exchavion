"use strict";

const marketMode = document.querySelector("[data-market-mode]").dataset.marketMode;
const historicalOnly = marketMode === "fincrux";
const yahoo = marketMode === "yahoo";
const streaming = marketMode === "upstox";
const searchForm = document.querySelector("#instrument-search");
const searchMessage = document.querySelector("#market-search-message");
const results = document.querySelector("#instrument-results");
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
let chartRequest;
let quoteTimer;
let quoteRequest;
let displayedTradeTime;
let searchRequest;
let latestQuote;

async function getData(path, parameters, signal) {
    const query = new URLSearchParams(parameters);
    const response = await fetch(`/market/${path}?${query}`, { signal });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error ?? "Market data unavailable.");
    return data;
}

async function search(term) {
    searchRequest?.abort();
    const request = new AbortController();
    searchRequest = request;
    searchMessage.textContent = yahoo ? "Searching NSE, BSE, and U.S. stocks…" : "Searching NSE and BSE…";
    try {
        const matches = await getData("instruments", { q: term }, request.signal);
        if (searchRequest !== request) return;
        searchMessage.textContent = matches.length ? "" : "No matching stocks.";
        results.replaceChildren();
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
            button.addEventListener("click", () => selectInstrument(instrument, button));
            item.append(button);
            results.append(item);
        }
        if (!selected && matches.length) selectInstrument(matches[0], results.querySelector("button"));
    } catch (error) {
        if (!request.signal.aborted) searchMessage.textContent = error.message;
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
        chartStatus.textContent = bars.length
            ? `${ranges[range].label} · ${marketTime}${range === "1D" && chartDay ? " · Session " + chartDay : ""}`
            : "No candles for this range.";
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
        updateCandle(quote);
    } catch (error) {
        if (!request.signal.aborted) quoteStatus.textContent = error.message;
    } finally {
        if (!request.signal.aborted && selected === instrument) {
            quoteTimer = setTimeout(() => pollQuote(instrument), 1200);
        }
    }
}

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

function updateCandle(quote) {
    if (!bars || !quote.connected || quote.status !== "NORMAL_OPEN" || quote.price == null || !quote.lastTradeTime
            || quote.lastTradeTime === displayedTradeTime) return;
    const offset = 330 * 60_000;
    const indiaDate = new Date(quote.lastTradeTime + offset).toISOString().slice(0, 10);
    const midnight = Date.parse(`${indiaDate}T00:00:00+05:30`);
    const open = midnight + (9 * 60 + 15) * 60_000;
    const period = ranges[range].minutes * 60_000;
    const timestamp = range === "1M" ? midnight : open + Math.floor((quote.lastTradeTime - open) / period) * period;
    if (range === "1D" && chartDay !== indiaDate) {
        if (indiaDate < chartDay) return;
        bars = [];
        chartDay = indiaDate;
        chartStatus.textContent = `15-minute candles · IST · Session ${chartDay}`;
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
    search(document.querySelector("#stock-query").value);
});
if (streaming || yahoo) {
    search(document.querySelector("#stock-query").value);
} else if (historicalOnly) {
    quoteStatus.textContent = "Fincrux · Historical daily prices";
} else {
    document.querySelector("#market-setup").hidden = false;
    for (const input of searchForm.elements) input.disabled = true;
    for (const button of rangeButtons) button.disabled = true;
}
