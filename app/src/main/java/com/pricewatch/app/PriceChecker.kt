package com.pricewatch.app

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

/** Why an alert fired, if one did. */
enum class AlertReason { NEW_LOW, BACK_AT_LOW, TARGET_HIT, BACK_IN_STOCK }

/** [backInStock] is also set when a price alert fires for an item that was out of stock last time. */
data class CheckResult(val item: WatchItem, val alert: AlertReason?, val backInStock: Boolean = false)

class PriceChecker(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** Checks every item, saves results, sends notifications and refreshes the widget. */
    fun checkAll() {
        val store = ItemStore(context)
        val before = store.load()
        val originalUrls = before.associate { it.id to it.urls }
        val updated = before.map { item ->
            val result = check(item)
            result.alert?.let { Notifier.notifyPrice(context, result.item, it, result.backInStock) }
            result.item
        }
        // Merge by id so edits made in the app during the check aren't lost.
        val latest = store.load().associateBy { it.id }
        store.save(latest.values.map { cur ->
            val checked = updated.firstOrNull { it.id == cur.id }
            if (checked == null) cur
            else cur.copy(
                // Keep the cleaned-up links, unless they were edited during the check.
                urls = if (cur.urls == originalUrls[cur.id]) checked.urls else cur.urls,
                history = checked.history,
                lastChecked = checked.lastChecked,
                lastError = checked.lastError,
                lastAlertedPrice = checked.lastAlertedPrice,
                stock = checked.stock,
                storeStock = checked.storeStock,
            )
        })
        PriceWidget.updateAll(context)
    }

    fun check(item: WatchItem): CheckResult {
        if (item.urls.isEmpty()) {
            return CheckResult(item.copy(lastError = "Add a store link to start tracking"), null)
        }
        val now = System.currentTimeMillis()
        val outcomes = item.urls.map { fetch(Links.clean(it)) }
        val resolvedUrls = outcomes.map { it.url }.distinct()
        val readings = outcomes.mapNotNull { o -> o.price?.let { PricePoint(now, it, storeName(o.host), o.stock) } }
        // A store that failed to load or showed a robot check tells us nothing about stock.
        val storeStock = outcomes.filter { it.price != null || it.stock != Stock.UNKNOWN }
            .groupBy { storeName(it.host) }
            .mapValues { (_, os) -> Stock.best(os.map { it.stock }) }
        val overall = if (storeStock.isEmpty()) item.stock else Stock.best(storeStock.values)
        // Prefer the cheapest store that can actually sell it; an out-of-stock price is only a fallback.
        val best = readings.filter { it.stock.buyable }.minByOrNull { it.price }
            ?: readings.minByOrNull { it.price }
            ?: return CheckResult(
                item.copy(
                    urls = resolvedUrls,
                    lastChecked = now,
                    stock = overall,
                    storeStock = storeStock.ifEmpty { item.storeStock },
                    lastError = outcomes.mapNotNull { it.problem }.distinct().joinToString("\n")
                        .ifEmpty { "Couldn't read a price from any link" },
                ),
                null,
            )
        return evaluate(item.copy(urls = resolvedUrls), best, now, overall, storeStock)
    }

    companion object {
        /** Decide whether this reading deserves an alert, and record it. */
        fun evaluate(
            item: WatchItem,
            reading: PricePoint,
            now: Long,
            stock: Stock = reading.stock,
            storeStock: Map<String, Stock> = mapOf(reading.store to reading.stock),
        ): CheckResult {
            // Lows only count prices you could buy at, so an out-of-stock "deal" never sets the bar.
            val previousLow = item.lowest?.price
            val previousPrice = item.current?.price
            val wasOutOfStock = item.isOutOfStock || item.current?.stock == Stock.OUT_OF_STOCK
            val history = (item.history + reading).takeLast(ItemStore.MAX_HISTORY)
            val alreadyAlerted = item.lastAlertedPrice != null && reading.price >= item.lastAlertedPrice
            val backInStock = item.isOutOfStock && (stock == Stock.IN_STOCK || stock == Stock.PREORDER)

            val priceReason = when {
                // A price you can't buy at isn't worth celebrating.
                !reading.stock.buyable -> null
                // First reading is the baseline: nothing to compare against yet.
                previousLow != null && reading.price < previousLow -> AlertReason.NEW_LOW
                // Climbed back up (or sold out), then returned to the all-time low.
                previousLow != null && previousPrice != null && reading.price <= previousLow &&
                    (previousPrice > previousLow || wasOutOfStock) -> AlertReason.BACK_AT_LOW
                item.targetPrice != null && reading.price <= item.targetPrice && !alreadyAlerted ->
                    AlertReason.TARGET_HIT
                else -> null
            }
            val reason = priceReason ?: if (backInStock) AlertReason.BACK_IN_STOCK else null
            // Once the price climbs back above what we alerted on, allow a fresh alert later.
            val alertedPrice = when {
                priceReason != null -> reading.price
                item.lastAlertedPrice != null && reading.price > item.lastAlertedPrice -> null
                else -> item.lastAlertedPrice
            }
            return CheckResult(
                item.copy(
                    history = history, lastChecked = now, lastError = null, lastAlertedPrice = alertedPrice,
                    stock = stock, storeStock = storeStock,
                ),
                reason,
                backInStock,
            )
        }

        fun hostOf(url: String): String =
            try { URI(url.trim()).host?.removePrefix("www.") ?: "" } catch (e: Exception) { "" }

        fun storeName(host: String): String = when {
            "amazon." in host || host == "a.co" || "amzn." in host -> "Amazon"
            "walmart." in host -> "Walmart"
            "bestbuy." in host -> "Best Buy"
            "target." in host -> "Target"
            "gamestop." in host -> "GameStop"
            "nintendo." in host -> "Nintendo"
            "costco." in host -> "Costco"
            else -> host
        }
    }

    /** [url] is the link to keep: Amazon short links become amazon.com/dp/ASIN. */
    private data class Outcome(
        val price: Double?,
        val host: String,
        val problem: String?,
        val url: String,
        val stock: Stock = Stock.UNKNOWN,
    )

    /**
     * Try a plain HTTP request first (fast, cheap). If that's blocked or the
     * price isn't in the raw HTML, load the page in a real browser engine.
     */
    private fun fetch(url: String): Outcome {
        var host = hostOf(url)
        var finalUrl = url
        var lastHtml: String? = null

        fun resolved(): String {
            if (storeName(host) != "Amazon") return url
            val asin = Links.asinFromUrl(finalUrl) ?: lastHtml?.let { Links.asinFromHtml(it) } ?: return url
            return Links.amazonProductUrl(asin, host)
        }

        httpGet(url)?.let { (html, landedOn) ->
            finalUrl = landedOn
            host = hostOf(landedOn).ifEmpty { host }
            lastHtml = html
            PriceParser.extract(html, host)?.let {
                return Outcome(it, host, null, resolved(), StockParser.detect(html, host))
            }
        }

        // Retry with the clean product link if a short link resolved to one.
        val target = resolved()
        val page = try { WebViewFetcher.load(context, target) } catch (e: Exception) { null }
        if (page != null) {
            finalUrl = page.finalUrl
            host = hostOf(page.finalUrl).ifEmpty { host }
            lastHtml = page.html
            PriceParser.extract(page.html, host)?.let {
                return Outcome(it, host, null, resolved(), StockParser.detect(page.html, host))
            }
        }

        val store = storeName(host)
        val html = lastHtml
        val blocked = html != null && PriceParser.looksBlocked(html)
        val stock = if (html == null || blocked) Stock.UNKNOWN else StockParser.detect(html, host)
        html?.let { DebugPages.save(context, store, finalUrl, it) }
        val problem = when {
            html == null -> "$store: couldn't load the page"
            blocked -> "$store showed a robot check, will retry next time"
            stock == Stock.OUT_OF_STOCK -> "$store: out of stock"
            else -> "$store: no price on the page (out of stock?)"
        }
        return Outcome(null, host, problem, resolved(), stock)
    }

    /** Returns the page HTML and the URL it ended up on after redirects. */
    private fun httpGet(url: String): Pair<String, String>? = try {
        val req = Request.Builder()
            .url(url.trim())
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            )
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string()
            if (body == null) null else body to resp.request.url.toString()
        }
    } catch (e: Exception) {
        null
    }
}
