package com.pricewatch.app

import org.junit.Assert.assertEquals
import org.junit.Test

class StockParserTest {

    @Test fun amazonInStock() {
        val html = """<div id="availability" class="a-section"><span class="a-size-medium a-color-success"> In Stock </span></div>
            <input id="add-to-cart-button" type="submit">"""
        assertEquals(Stock.IN_STOCK, StockParser.detect(html, "amazon.com"))
    }

    @Test fun amazonOnlyFewLeft() {
        val html = """<div id="availability"><span class="a-color-price">Only 2 left in stock - order soon.</span></div>"""
        assertEquals(Stock.IN_STOCK, StockParser.detect(html, "amazon.com"))
    }

    @Test fun amazonCurrentlyUnavailable() {
        val html = """<div id="availability" class="a-section"><span class="a-color-price a-text-bold">Currently unavailable.</span>
            <br>We don't know when or if this item will be back in stock.</div>"""
        assertEquals(Stock.OUT_OF_STOCK, StockParser.detect(html, "amazon.com"))
    }

    @Test fun amazonOnlyResellers() {
        val html = """<span class="a-offscreen">$89.99</span><a id="buybox-see-all-buying-choices" href="#">See All Buying Options</a>"""
        assertEquals(Stock.OUT_OF_STOCK, StockParser.detect(html, "amazon.com"))
    }

    @Test fun amazonPreorder() {
        val html = """<div id="availability"><span>This item will be released on March 5, 2027. Pre-order now.</span></div>"""
        assertEquals(Stock.PREORDER, StockParser.detect(html, "amazon.com"))
    }

    @Test fun walmart() {
        assertEquals(Stock.OUT_OF_STOCK,
            StockParser.detect("""{"product":{"availabilityStatus":"OUT_OF_STOCK"}}""", "walmart.com"))
        assertEquals(Stock.IN_STOCK,
            StockParser.detect("""{"product":{"availabilityStatus":"IN_STOCK"}}""", "walmart.com"))
    }

    @Test fun bestBuy() {
        assertEquals(Stock.OUT_OF_STOCK,
            StockParser.detect("""<button data-button-state="SOLD_OUT">Sold Out</button>""", "bestbuy.com"))
        assertEquals(Stock.IN_STOCK,
            StockParser.detect("""{"buttonState":"ADD_TO_CART","skuId":"1"}""", "bestbuy.com"))
    }

    @Test fun target() {
        val html = """{"shipping_options":{"availability_status":"OUT_OF_STOCK","loyalty_availability_status":"OUT_OF_STOCK"}}"""
        assertEquals(Stock.OUT_OF_STOCK, StockParser.detect(html, "target.com"))
        val ok = """{"shipping_options":{"availability_status":"IN_STOCK"}}"""
        assertEquals(Stock.IN_STOCK, StockParser.detect(ok, "target.com"))
    }

    @Test fun newegg() {
        assertEquals(Stock.OUT_OF_STOCK, StockParser.detect("""{"Item":{"Instock":false}}""", "newegg.com"))
    }

    @Test fun schemaOrgJsonLd() {
        val html = """<script type="application/ld+json">{"@type":"Product","offers":{"@type":"Offer",
            "price":"49.99","availability":"https://schema.org/OutOfStock"}}</script>"""
        assertEquals(Stock.OUT_OF_STOCK, StockParser.detect(html, "gamestop.com"))
        assertEquals(Stock.PREORDER,
            StockParser.detect(""""availability":"http://schema.org/PreOrder"""", "shop.example"))
    }

    @Test fun schemaOrgMicrodata() {
        val html = """<link itemprop="availability" href="https://schema.org/InStock" />"""
        assertEquals(Stock.IN_STOCK, StockParser.detect(html, "shop.example"))
    }

    @Test fun plainSoldOutLabel() {
        assertEquals(Stock.OUT_OF_STOCK, StockParser.detect("<button disabled>Sold Out</button>", "shop.example"))
    }

    @Test fun unknownWhenPageSaysNothing() {
        assertEquals(Stock.UNKNOWN, StockParser.detect("<html><body>$49.99</body></html>", "shop.example"))
    }

    @Test fun bestAcrossStores() {
        assertEquals(Stock.IN_STOCK, Stock.best(listOf(Stock.OUT_OF_STOCK, Stock.IN_STOCK)))
        assertEquals(Stock.UNKNOWN, Stock.best(listOf(Stock.OUT_OF_STOCK, Stock.UNKNOWN)))
        assertEquals(Stock.OUT_OF_STOCK, Stock.best(listOf(Stock.OUT_OF_STOCK, Stock.OUT_OF_STOCK)))
    }
}
