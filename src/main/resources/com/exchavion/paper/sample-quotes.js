"use strict";

const quoteStatus = document.querySelector("#sample-quote-status");
const expiresAt = performance.now() + Number(quoteStatus.dataset.remainingMs);

function showQuoteStatus() {
    const seconds = Math.max(0, Math.ceil((expiresAt - performance.now()) / 1000));
    quoteStatus.textContent = seconds ? `Fresh · ${seconds}s left` : "Stale · Publish a new quote";
    quoteStatus.classList.toggle("sell", seconds === 0);
    return seconds;
}

const status = quoteStatus.dataset.status;
if ((status === "FRESH" || status === "STALE") && showQuoteStatus()) {
    const timer = setInterval(() => {
        if (!showQuoteStatus()) clearInterval(timer);
    }, 250);
}
