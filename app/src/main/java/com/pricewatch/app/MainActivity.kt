package com.pricewatch.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.Observer
import androidx.work.WorkInfo
import androidx.work.WorkManager

class MainActivity : Activity() {

    private lateinit var store: ItemStore
    private lateinit var list: LinearLayout
    private lateinit var checkButton: Button
    private val workObserver = Observer<List<WorkInfo>> { infos ->
        val running = infos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
        checkButton.isEnabled = !running
        checkButton.text = if (running) "Checking…" else "Check now"
        checkButton.alpha = if (running) 0.6f else 1f
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ItemStore(this)
        window.statusBarColor = Theme.BG
        window.navigationBarColor = Theme.BG

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        // Header: gradient wordmark + tagline.
        root.addView(TextView(this).apply {
            text = "Price Watch"
            textSize = 32f
            setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL))
            setTextColor(Theme.TEXT)
            post {
                paint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, Theme.CYAN, Theme.VIOLET, Shader.TileMode.CLAMP)
                invalidate()
            }
        })
        root.addView(text("Alerts you when prices hit rock bottom", 14f, Theme.MUTED).apply {
            setPadding(0, dp(2), 0, dp(18))
        })

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        checkButton = pill("Check now", filled = true) { PriceCheckWorker.runNow(this@MainActivity) }
        val addButton = pill("+ Add item", filled = false) { editDialog(null) }
        buttons.addView(checkButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        buttons.addView(addButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
        root.addView(buttons)

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(list)

        root.addView(text(
            "Checks every 6 hours. Tap an item to edit it, long-press to open the cheapest store.",
            12f, Theme.MUTED,
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Theme.BG)
            isFillViewport = true
            addView(root)
        })

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(PriceCheckWorker.nowWorkName())
            .observeForever(workObserver)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroy() {
        WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(PriceCheckWorker.nowWorkName())
            .removeObserver(workObserver)
        super.onDestroy()
    }

    private fun render() {
        list.removeAllViews()
        val items = store.load()
        if (items.isEmpty()) {
            list.addView(text("Nothing watched yet. Tap + Add item.", 15f, Theme.MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(40), 0, dp(40))
            })
        }
        items.forEach { list.addView(card(it)) }
        PriceWidget.updateAll(this)
    }

    private fun card(item: WatchItem): View {
        val cur = item.current
        val low = item.lowest
        val atLow = item.isAtLowest
        val soldOut = item.isOutOfStock
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(if (atLow) Theme.CARD_LOW else Theme.CARD)
                setStroke(dp(1), when {
                    atLow -> Theme.GREEN
                    soldOut -> 0x66FF6B81
                    else -> 0x22FFFFFF
                })
            }
            if (Build.VERSION.SDK_INT >= 28 && atLow) {
                elevation = dp(8).toFloat()
                outlineSpotShadowColor = Theme.GREEN
                outlineAmbientShadowColor = Theme.GREEN
            }
            setOnClickListener { editDialog(item) }
            setOnLongClickListener {
                openLink(item.bestLink)
                true
            }
        }

        // Title row with optional LOWEST badge.
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(text(item.name, 16f, Theme.TEXT, bold = true).apply {
            maxLines = 2
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (atLow) titleRow.addView(badge("LOWEST", Theme.GREEN, filled = true))
        when (item.stock) {
            Stock.OUT_OF_STOCK -> titleRow.addView(badge("OUT OF STOCK", Theme.RED, filled = true))
            Stock.PREORDER -> titleRow.addView(badge("PRE-ORDER", Theme.VIOLET, filled = false))
            Stock.IN_STOCK -> if (!atLow) titleRow.addView(badge("IN STOCK", Theme.GREEN, filled = false))
            Stock.UNKNOWN -> {}
        }
        box.addView(titleRow)

        // Big price + change since the previous reading.
        val priceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(8), 0, 0)
        }
        priceRow.addView(text(cur?.let { Format.money(it.price) } ?: "—", 34f,
            when {
                atLow -> Theme.GREEN
                soldOut -> Theme.MUTED
                else -> Theme.TEXT
            }).apply {
            setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL))
        })
        val prev = item.history.dropLast(1).lastOrNull()
        if (cur != null && prev != null && prev.price != cur.price) {
            val down = cur.price < prev.price
            priceRow.addView(text(
                (if (down) "  ▼ " else "  ▲ ") + Format.money(kotlin.math.abs(cur.price - prev.price)),
                14f, if (down) Theme.GREEN else Theme.RED, bold = true,
            ).apply { setPadding(0, 0, 0, dp(6)) })
        }
        box.addView(priceRow)
        if (cur != null) {
            val note = if (cur.stock == Stock.OUT_OF_STOCK) " · out of stock there" else ""
            box.addView(text("at ${cur.store}$note", 13f, if (note.isEmpty()) Theme.MUTED else Theme.RED))
        }

        // Price-trend sparkline.
        if (item.history.size >= 2) {
            box.addView(ImageView(this).apply {
                setPadding(0, dp(12), 0, dp(4))
                post {
                    setImageBitmap(Sparkline.render(item.history.map { it.price }, width, dp(56), atLow))
                }
            }, LinearLayout.LayoutParams(-1, dp(72)))
        }

        // Straight to the store that has the best price right now.
        if (cur != null && item.bestLink != null) {
            box.addView(text("Open ${cur.store} · ${Format.money(cur.price)} ›", 14f,
                if (atLow) Theme.GREEN else Theme.CYAN, bold = true).apply {
                setPadding(0, dp(10), 0, dp(2))
                setOnClickListener { openLink(item.bestLink) }
            })
        }

        val details = buildList {
            if (!atLow && low != null && item.history.size > 1) {
                add("Lowest ${Format.money(low.price)} at ${low.store} on " +
                    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(low.time))
            }
            if (item.storeStock.size > 1 || (item.storeStock.isNotEmpty() && item.stock != Stock.UNKNOWN)) {
                add(item.storeStock.entries.joinToString(" · ") { (s, k) -> "$s: ${k.label.lowercase()}" })
            }
            item.targetPrice?.let { add("Target ${Format.money(it)}") }
            add("${item.urls.size} store link${if (item.urls.size == 1) "" else "s"} · checked ${Format.ago(item.lastChecked)}")
        }
        box.addView(text(details.joinToString("\n"), 12f, Theme.MUTED).apply {
            setPadding(0, dp(8), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        item.lastError?.let { box.addView(text(it, 12f, 0xFFFFC266.toInt()).apply { setPadding(0, dp(4), 0, 0) }) }
        if (item.lastError != null && DebugPages.files(this).isNotEmpty()) {
            box.addView(text("Share what the app saw ›", 13f, Theme.CYAN, bold = true).apply {
                setPadding(0, dp(10), 0, 0)
                setOnClickListener { DebugPages.share(this@MainActivity) }
            })
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            addView(box)
        }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
    }

    private fun openLink(url: String?) {
        if (url == null) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open $url", Toast.LENGTH_SHORT).show()
        }
    }

    private fun badge(label: String, color: Int, filled: Boolean) =
        text(label, 11f, if (filled) Theme.BG else color, bold = true).apply {
            letterSpacing = 0.1f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                if (filled) setColor(color) else setStroke(dp(1), color)
            }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) }
        }

    private fun pill(label: String, filled: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        setTextColor(if (filled) Theme.BG else Theme.TEXT)
        stateListAnimator = null
        background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            if (filled) intArrayOf(Theme.CYAN, Theme.VIOLET) else intArrayOf(Theme.CARD, Theme.CARD),
        ).apply {
            cornerRadius = dp(99).toFloat()
            if (!filled) setStroke(dp(1), 0x33FFFFFF)
        }
        setOnClickListener { onClick() }
    }

    private fun editDialog(existing: WatchItem?) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val name = EditText(this).apply {
            hint = "Item name"
            setText(existing?.name ?: "")
        }
        val urls = EditText(this).apply {
            hint = "Paste product links (Amazon, Best Buy, Walmart, Target…)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
            minLines = 3
            gravity = Gravity.TOP
            setText(existing?.urls?.joinToString("\n") ?: "")
        }
        val target = EditText(this).apply {
            hint = "Target price (optional)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(existing?.targetPrice?.toString() ?: "")
        }
        form.addView(name)
        form.addView(urls)
        form.addView(target)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (existing == null) "Watch an item" else "Edit item")
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim()
                if (n.isEmpty()) {
                    Toast.makeText(this, "Give the item a name", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val links = Links.extract(urls.text.toString())
                val t = target.text.toString().trim().removePrefix("$").toDoubleOrNull()
                val item = existing?.copy(name = n, urls = links, targetPrice = t, lastAlertedPrice = null)
                    ?: WatchItem(name = n, urls = links, targetPrice = t)
                store.upsert(item)
                render()
                if (links.isNotEmpty()) PriceCheckWorker.runNow(this)
            }
            .setNegativeButton("Cancel", null)
        if (existing != null) {
            dialog.setNeutralButton("Delete") { _, _ ->
                store.delete(existing.id)
                render()
            }
        }
        dialog.show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
