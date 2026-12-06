package com.pricewatch.app

/** Whether a store will actually sell the item right now. */
enum class Stock {
    IN_STOCK, PREORDER, OUT_OF_STOCK, UNKNOWN;

    /** Out of stock is the only state that blocks a purchase; unknown gets the benefit of the doubt. */
    val buyable: Boolean get() = this != OUT_OF_STOCK

    val label: String
        get() = when (this) {
            IN_STOCK -> "In stock"
            PREORDER -> "Pre-order"
            OUT_OF_STOCK -> "Out of stock"
            UNKNOWN -> "Stock unknown"
        }

    companion object {
        fun parse(s: String?): Stock = entries.firstOrNull { it.name == s } ?: UNKNOWN

        /**
         * The best status across several stores: one store in stock means the item is buyable,
         * and it only counts as out of stock when every store says so.
         */
        fun best(all: Collection<Stock>): Stock = when {
            IN_STOCK in all -> IN_STOCK
            PREORDER in all -> PREORDER
            UNKNOWN in all || all.isEmpty() -> UNKNOWN
            else -> OUT_OF_STOCK
        }
    }
}

/**
 * Reads whether a retailer product page says the item is in stock.
 *
 * Pure Kotlin so it can be unit tested on the JVM. Store-specific signals are
 * checked first (they describe the main offer), then schema.org availability,
 * which most stores include for Google Shopping.
 */
object StockParser {

    private fun rx(p: String) = Regex(p, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private class Rule(val pattern: Regex, val stock: Stock)

    private infix fun String.means(s: Stock) = Rule(rx(this), s)

    private val amazon = listOf(
        // The availability box under the buy box: "In Stock", "Only 3 left", "Currently unavailable".
        """id="(?:availability|outOfStock)[^"]*".{0,600}?(?:currently unavailable|temporarily out of stock|out of stock)""" means Stock.OUT_OF_STOCK,
        // No buy box of Amazon's own, only marked-up resellers.
        """id="(?:buybox-see-all-buying-choices|outOfStockBuyBox)""" means Stock.OUT_OF_STOCK,
        """id="availability".{0,600}?(?:pre-?order|will be released on|not yet released)""" means Stock.PREORDER,
        """id="availability".{0,600}?(?:in stock|left in stock|usually ships|available to ship)""" means Stock.IN_STOCK,
        """id="(?:add-to-cart-button|buy-now-button)"""" means Stock.IN_STOCK,
        """id="(?:preorder-button|buy-now-button-preorder)""" means Stock.PREORDER,
    )

    private val walmart = listOf(
        """"availabilityStatus"\s*:\s*"(?:OUT_OF_STOCK|NOT_AVAILABLE)"""" means Stock.OUT_OF_STOCK,
        """"availabilityStatus"\s*:\s*"PRE_ORDER"""" means Stock.PREORDER,
        """"availabilityStatus"\s*:\s*"IN_STOCK"""" means Stock.IN_STOCK,
    )

    private val bestBuy = listOf(
        """"buttonState"\s*:\s*"(?:SOLD_OUT|COMING_SOON|UNAVAILABLE|NOT_AVAILABLE)"""" means Stock.OUT_OF_STOCK,
        """"buttonState"\s*:\s*"PRE_ORDER"""" means Stock.PREORDER,
        """"buttonState"\s*:\s*"(?:ADD_TO_CART|CHECK_STORES)"""" means Stock.IN_STOCK,
        """data-button-state="SOLD_OUT"""" means Stock.OUT_OF_STOCK,
        """data-button-state="PRE_ORDER"""" means Stock.PREORDER,
        """data-button-state="ADD_TO_CART"""" means Stock.IN_STOCK,
    )

    private val target = listOf(
        """"shipping_options"\s*:\s*\{[^}]*?"availability_status"\s*:\s*"(?:OUT_OF_STOCK|UNAVAILABLE|DISCONTINUED)"""" means Stock.OUT_OF_STOCK,
        """"shipping_options"\s*:\s*\{[^}]*?"availability_status"\s*:\s*"PRE_ORDER_SELLABLE"""" means Stock.PREORDER,
        """"shipping_options"\s*:\s*\{[^}]*?"availability_status"\s*:\s*"IN_STOCK"""" means Stock.IN_STOCK,
        """data-test="(?:outOfStockMessage|soldOutMessage|notAvailableMessage)"""" means Stock.OUT_OF_STOCK,
        """data-test="preorderButton"""" means Stock.PREORDER,
        """data-test="(?:shippingButton|orderPickupButton|addToCartButton)"""" means Stock.IN_STOCK,
    )

    private val newegg = listOf(
        """"Instock"\s*:\s*false""" means Stock.OUT_OF_STOCK,
        """"Instock"\s*:\s*true""" means Stock.IN_STOCK,
        """class="product-inventory"[^>]*>.{0,80}?out of stock""" means Stock.OUT_OF_STOCK,
    )

    private val gameStop = listOf(
        """"availability"\s*:\s*"(?:NOT_AVAILABLE|OUT_OF_STOCK)"""" means Stock.OUT_OF_STOCK,
        """data-buttontext="Not Available"""" means Stock.OUT_OF_STOCK,
        """data-buttontext="Pre-?Order"""" means Stock.PREORDER,
        """data-buttontext="Add to Cart"""" means Stock.IN_STOCK,
    )

    // schema.org: "availability": "https://schema.org/InStock", or <link itemprop="availability" href=...>.
    private val schemaValue = rx("""(?:"availability"\s*:\s*"|itemprop="availability"[^>]*?(?:href|content)=")(?:https?://schema\.org/)?([A-Za-z]+)""")

    private val outPhrases = rx(
        """>\s*(?:sold out|out of stock|currently unavailable|temporarily out of stock|no longer available)\s*<"""
    )

    /** Returns what the page says about stock, or [Stock.UNKNOWN] if it says nothing we recognise. */
    fun detect(html: String, host: String = ""): Stock {
        val h = host.lowercase()
        val rules = when {
            "amazon." in h -> amazon
            "walmart." in h -> walmart
            "bestbuy." in h -> bestBuy
            "target." in h -> target
            "newegg." in h -> newegg
            "gamestop." in h -> gameStop
            else -> emptyList()
        }
        rules.firstOrNull { it.pattern.containsMatchIn(html) }?.let { return it.stock }

        schemaValue.find(html)?.let { m -> schemaStock(m.groupValues[1])?.let { return it } }

        // Last resort: a plain "Sold out" label on its own in the page.
        if (outPhrases.containsMatchIn(html)) return Stock.OUT_OF_STOCK
        return Stock.UNKNOWN
    }

    private fun schemaStock(v: String): Stock? = when (v.lowercase()) {
        "instock", "limitedavailability", "onlineonly", "instoreonly" -> Stock.IN_STOCK
        "preorder", "presale", "backorder" -> Stock.PREORDER
        "outofstock", "soldout", "discontinued" -> Stock.OUT_OF_STOCK
        else -> null
    }
}
