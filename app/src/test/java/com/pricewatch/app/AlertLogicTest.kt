package com.pricewatch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertLogicTest {
    private fun step(item: WatchItem, price: Double, t: Long): CheckResult =
        PriceChecker.evaluate(item, PricePoint(t, price, "Amazon"), t)

    private fun step(item: WatchItem, price: Double, t: Long, stock: Stock): CheckResult =
        PriceChecker.evaluate(item, PricePoint(t, price, "Amazon", stock), t)

    @Test fun firstReadingIsBaselineOnly() {
        val r = step(WatchItem(name = "x", urls = listOf("u")), 60.0, 1)
        assertNull(r.alert)
        assertEquals(1, r.item.history.size)
    }

    @Test fun dropBelowLowAlerts() {
        var item = step(WatchItem(name = "x"), 60.0, 1).item
        item = step(item, 60.0, 2).also { assertNull(it.alert) }.item
        val r = step(item, 49.0, 3)
        assertEquals(AlertReason.NEW_LOW, r.alert)
    }

    @Test fun returningToLowAlertsOnceThenQuiet() {
        var item = step(WatchItem(name = "x"), 50.0, 1).item
        item = step(item, 60.0, 2).item
        val back = step(item, 50.0, 3)
        assertEquals(AlertReason.BACK_AT_LOW, back.alert)
        assertNull(step(back.item, 50.0, 4).alert)
    }

    @Test fun targetPriceAlertsOnceUntilPriceRises() {
        // Even the first reading alerts when it's already at the target.
        var item = step(WatchItem(name = "x", targetPrice = 45.0), 40.0, 1).let {
            assertEquals(AlertReason.TARGET_HIT, it.alert); it.item
        }
        assertNull(step(item, 40.0, 2).alert)
        item = step(item, 47.0, 3).item
        assertNull(item.lastAlertedPrice)
    }

    @Test fun outOfStockDropDoesNotAlert() {
        var item = step(WatchItem(name = "x"), 60.0, 1, Stock.IN_STOCK).item
        val r = step(item, 39.0, 2, Stock.OUT_OF_STOCK)
        assertNull(r.alert)
        assertTrue(r.item.isOutOfStock)
        assertFalse(r.item.isAtLowest)
        // The out-of-stock price doesn't become the lowest.
        assertEquals(60.0, r.item.lowest!!.price, 0.001)
    }

    @Test fun outOfStockDoesNotTriggerTarget() {
        val r = step(WatchItem(name = "x", targetPrice = 45.0), 40.0, 1, Stock.OUT_OF_STOCK)
        assertNull(r.alert)
        assertNull(r.item.lastAlertedPrice)
    }

    @Test fun backInStockAlerts() {
        var item = step(WatchItem(name = "x"), 50.0, 1, Stock.IN_STOCK).item
        item = step(item, 55.0, 2, Stock.OUT_OF_STOCK).item
        val r = step(item, 55.0, 3, Stock.IN_STOCK)
        assertEquals(AlertReason.BACK_IN_STOCK, r.alert)
        assertTrue(r.backInStock)
        assertNull(step(r.item, 55.0, 4, Stock.IN_STOCK).alert)
    }

    @Test fun backInStockAtNewLowIsAPriceAlert() {
        var item = step(WatchItem(name = "x"), 50.0, 1, Stock.IN_STOCK).item
        item = step(item, 30.0, 2, Stock.OUT_OF_STOCK).item
        val r = step(item, 45.0, 3, Stock.IN_STOCK)
        assertEquals(AlertReason.NEW_LOW, r.alert)
        assertTrue(r.backInStock)
    }

    @Test fun backInStockAtSameLowAlertsBackAtLow() {
        var item = step(WatchItem(name = "x"), 50.0, 1, Stock.IN_STOCK).item
        item = step(item, 50.0, 2, Stock.OUT_OF_STOCK).item
        assertEquals(AlertReason.BACK_AT_LOW, step(item, 50.0, 3, Stock.IN_STOCK).alert)
    }

    @Test fun unknownStockStillAlerts() {
        // Unknown stock (page said nothing) still alerts, so detection gaps don't silence alerts.
        var item = step(WatchItem(name = "x"), 60.0, 1, Stock.UNKNOWN).item
        assertEquals(AlertReason.NEW_LOW, step(item, 50.0, 2, Stock.UNKNOWN).alert)
    }
}
