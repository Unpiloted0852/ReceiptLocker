package com.example.receiptlocker.ocr

import java.time.LocalDate
import java.util.Currency
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** One OCR line with its box in image pixels. */
data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val height get() = bottom - top
    val centerY get() = (top + bottom) / 2
}

data class ReceiptInfo(
    val store: String?,
    val date: LocalDate?,
    val amount: Double?,
    val currency: String?,
    /** True when this reads like a till receipt rather than a letter/form. */
    val looksLikeReceipt: Boolean,
    /** Best guess at a title for non-receipt documents: the most prominent line near the top. */
    val heading: String?,
)

/**
 * Pulls store, date and total out of receipt OCR. Pure Kotlin so it is unit-tested on the JVM.
 *
 * Lines are first grouped into rows (things side by side on the paper), because OCR usually
 * returns "TOTAL" and "12.34" as separate blocks even though they sit on the same row.
 */
object ReceiptParser {

    fun parse(lines: List<OcrLine>, today: LocalDate = LocalDate.now(), defaultCurrency: String? = localCurrency()): ReceiptInfo {
        if (lines.isEmpty()) return ReceiptInfo(null, null, null, null, false, null)
        val rows = toRows(lines)
        val raw = rows.joinToString("\n")
        val currency = detectCurrency(raw) ?: defaultCurrency
        val amount = findTotal(rows)
        val date = findDate(rows, today, isEuropean = currency in setOf("€", "£", "CHF") || raw.contains("EUR"))
        val store = findStore(lines.sortedBy { it.top })
        val priceCount = rows.count { r -> priceRegex.containsMatchIn(r) }
        val lower = raw.lowercase()
        val receiptish = amount != null &&
            (totalKeywords.any { lower.contains(it) } || cardKeywords.any { lower.contains(it) } || priceCount >= 3)
        return ReceiptInfo(store, date, amount, currency, receiptish, findHeading(lines))
    }

    // ------------------------------------------------------------------ rows

    fun toRows(lines: List<OcrLine>): List<String> {
        val sorted = lines.filter { it.text.isNotBlank() }.sortedBy { it.centerY }
        val rows = mutableListOf<MutableList<OcrLine>>()
        for (l in sorted) {
            val row = rows.lastOrNull()
            val ref = row?.let { r -> r.maxOf { it.bottom } to r.minOf { it.top } }
            if (row != null && ref != null) {
                val overlap = min(ref.first, l.bottom) - max(ref.second, l.top)
                if (overlap > 0.5 * min(l.height, ref.first - ref.second)) { row += l; continue }
            }
            rows += mutableListOf(l)
        }
        return rows.map { r -> r.sortedBy { it.left }.joinToString("  ") { it.text.trim() } }
    }

    // ----------------------------------------------------------------- money

    private val priceRegex = Regex("(?<![\\d.,])(\\d{1,3}(?:[.,\\s]\\d{3})*|\\d+)\\s?[.,]\\s?(\\d{2})(?![\\d.,]*\\d)")

    private val totalKeywords = listOf(
        "total", "grand total", "amount due", "balance due", "to pay", "sum",
        "summe", "gesamt", "betrag", "endbetrag", "gesamtsumme", "zu zahlen", "zahlbetrag",
        "totaal", "totale", "somme", "montant", "importe",
    )
    private val ignoreKeywords = listOf(
        "subtotal", "sub total", "sub-total", "zwischensumme",
        "tax", "mwst", "vat", "ust", "tva", "iva", "gst", "netto", "net ",
        "change", "rückgeld", "wechselgeld", "monnaie", "cambio",
        "discount", "rabatt", "remise", "descuento", "savings", "you saved", "tip",
    )
    private val cardKeywords = listOf(
        "card", "karte", "credit", "debit", "visa", "mastercard", "amex", "girocard", "ec-cash",
        "charged", "belastet", "zahlung", "paid", "bezahlt", "approved",
    )

    fun amountsIn(text: String): List<Double> = priceRegex.findAll(text).mapNotNull { m ->
        if (looksLikeDate(m.value)) return@mapNotNull null
        val whole = m.groupValues[1].replace(Regex("[.,\\s]"), "")
        "$whole.${m.groupValues[2]}".toDoubleOrNull()
    }.filter { it >= 0.10 && it < 1_000_000 }.toList()

    private fun findTotal(rows: List<String>): Double? {
        val lower = rows.map { it.lowercase() }

        fun rowHits(keys: List<String>, i: Int) = keys.any { lower[i].contains(it) }
        fun nearbyAmount(i: Int): Double? {
            amountsIn(rows[i]).maxOrNull()?.let { return it }
            // Value printed under the label.
            if (i + 1 < rows.size && !rowHits(totalKeywords + ignoreKeywords, i + 1)) amountsIn(rows[i + 1]).maxOrNull()?.let { return it }
            return null
        }

        // 1) The card slip: what the bank actually charged.
        val card = rows.indices.filter { rowHits(cardKeywords, it) && !rowHits(listOf("change", "rückgeld", "tip"), it) }
            .mapNotNull { nearbyAmount(it) }
        // 2) Rows labelled as the total.
        val totals = rows.indices.filter { rowHits(totalKeywords, it) && !rowHits(ignoreKeywords, it) }
            .mapNotNull { nearbyAmount(it) }

        if (card.isNotEmpty() && totals.isNotEmpty()) {
            // Agreeing values are the answer; otherwise trust the charged amount if it's plausible.
            val agree = card.firstOrNull { c -> totals.any { kotlin.math.abs(it - c) < 0.005 } }
            return agree ?: card.max().takeIf { it >= totals.max() * 0.5 } ?: totals.max()
        }
        if (card.isNotEmpty()) return card.max()
        if (totals.isNotEmpty()) return totals.max()
        // 3) Fall back to the largest amount that isn't on a date/time row.
        return rows.indices
            .filterNot { i -> dateContext.any { lower[i].contains(it) } }
            .flatMap { amountsIn(rows[it]) }
            .maxOrNull()
    }

    private val dateContext = listOf("date", "datum", "fecha", "time", "zeit", "uhr", "hora")

    fun detectCurrency(raw: String): String? = when {
        raw.contains("€") || Regex("\\bEUR\\b").containsMatchIn(raw) -> "€"
        raw.contains("£") || raw.contains("GBP") -> "£"
        Regex("\\bCHF\\b").containsMatchIn(raw) -> "CHF"
        raw.contains("₹") || raw.contains("INR") -> "₹"
        raw.contains("¥") || raw.contains("JPY") -> "¥"
        raw.contains("$") || raw.contains("USD") -> "$"
        else -> null
    }

    private fun localCurrency(): String? = try {
        Currency.getInstance(Locale.getDefault()).getSymbol(Locale.getDefault()).let { if (it == "US$") "$" else it }
    } catch (e: Exception) { null }

    fun looksLikeDate(text: String): Boolean {
        val parts = text.replace(Regex("[^0-9.,]"), "").split(Regex("[.,]")).filter { it.isNotEmpty() }
        val n = parts.mapNotNull { it.toIntOrNull() }
        if (n.size != parts.size) return false
        if (n.size == 3) {
            val (a, b, c) = n
            return (a in 1..31 && b in 1..12) || (a in 1..12 && b in 1..31) || (a > 1990 && b in 1..12 && c in 1..31)
        }
        return false
    }

    // ------------------------------------------------------------------ date

    private val months = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "mär" to 3, "apr" to 4, "may" to 5, "mai" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "okt" to 10, "nov" to 11, "dec" to 12, "dez" to 12,
    )
    private const val MON = "(jan|feb|m[aä]r|apr|ma[iy]|jun|jul|aug|sep|o[ck]t|nov|de[cz])[a-zä]*\\.?"

    private val isoDate = Regex("\\b(20\\d{2})[-/.](\\d{1,2})[-/.](\\d{1,2})\\b")
    private val numDate = Regex("\\b([0-9OoIl]{1,2})\\s?[-/.]\\s?([0-9OoIl]{1,2})\\s?[-/.]\\s?((?:20)?[0-9OoIl]{2})\\b")
    private val dayMonDate = Regex("\\b(\\d{1,2})\\.?\\s*$MON\\s*,?\\s*((?:20)?\\d{2})\\b", RegexOption.IGNORE_CASE)
    private val monDayDate = Regex("\\b$MON\\s*(\\d{1,2}),?\\s+((?:20)?\\d{2})\\b", RegexOption.IGNORE_CASE)

    private fun findDate(rows: List<String>, today: LocalDate, isEuropean: Boolean): LocalDate? {
        val found = mutableListOf<Pair<LocalDate, Int>>()
        fun add(d: LocalDate?, conf: Int, row: Int) {
            if (d == null || d.isAfter(today) || d.isBefore(today.minusYears(30))) return
            val near = (row - 1..row).any { it >= 0 && dateContext.any { k -> rows[it].lowercase().contains(k) } }
            found += d to conf + if (near) 30 else 0
        }
        rows.forEachIndexed { i, row ->
            isoDate.findAll(row).forEach { m ->
                add(mk(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()), 100, i)
            }
            dayMonDate.findAll(row).forEach { m ->
                add(mk(year(m.groupValues[3]), months[monthKey(m.groupValues[2])] ?: 0, m.groupValues[1].toInt()), 90, i)
            }
            monDayDate.findAll(row).forEach { m ->
                add(mk(year(m.groupValues[3]), months[monthKey(m.groupValues[1])] ?: 0, m.groupValues[2].toInt()), 90, i)
            }
            numDate.findAll(row).forEach { m ->
                if (isoDate.containsMatchIn(m.value)) return@forEach
                val a = fixOcr(m.groupValues[1]); val b = fixOcr(m.groupValues[2]); val y = year(fixOcr(m.groupValues[3]).toString())
                val eu = mk(y, b, a); val us = mk(y, a, b)
                val pick = when {
                    eu != null && us == null -> eu
                    us != null && eu == null -> us
                    else -> if (isEuropean) eu else us
                }
                add(pick, 60, i)
            }
        }
        return found.sortedWith(compareByDescending<Pair<LocalDate, Int>> { it.second }.thenByDescending { it.first })
            .firstOrNull()?.first
    }

    private fun monthKey(s: String) = s.lowercase().take(3).replace("ä", "ä")
    private fun year(s: String) = s.toInt().let { if (it < 100) 2000 + it else it }
    private fun fixOcr(s: String) = s.replace('O', '0').replace('o', '0').replace('I', '1').replace('l', '1').toIntOrNull() ?: -1
    private fun mk(y: Int, m: Int, d: Int): LocalDate? = try { LocalDate.of(y, m, d) } catch (e: Exception) { null }

    // ----------------------------------------------------------------- store

    private val knownStores = listOf(
        "walmart", "target", "costco", "kroger", "safeway", "whole foods", "trader joe", "aldi", "lidl",
        "amazon", "starbucks", "mcdonald", "subway", "cvs", "walgreens", "home depot", "lowe's", "lowes",
        "ikea", "best buy", "apple", "nike", "adidas", "h&m", "zara", "rewe", "edeka", "kaufland",
        "penny", "netto", "rossmann", "dm-drogerie", "müller", "action", "shell", "aral", "esso",
        "apcoa", "contipark", "q-park", "parkhaus", "parking", "deutsche bahn", "db fernverkehr",
    )
    private val locationWords = listOf(
        "hauptbahnhof", "bahnhof", "airport", "flughafen", "station", "center", "zentrum", "mall", "galerie",
    )
    private val noiseWords = listOf(
        "receipt", "invoice", "rechnung", "beleg", "bon", "bill", "tax", "total", "subtotal", "date",
        "time", "cashier", "kasse", "thank", "danke", "welcome", "willkommen", "visit", "tel", "phone", "fax",
    )

    private fun findStore(lines: List<OcrLine>): String? {
        if (lines.isEmpty()) return null
        val medianH = lines.map { it.height }.sorted()[lines.size / 2].coerceAtLeast(1)
        var best: Pair<String, Int>? = null
        for ((index, line) in lines.take(15).withIndex()) {
            val text = line.text.trim()
            val lower = text.lowercase()
            var score = (15 - index) * 2
            if (knownStores.any { lower.contains(it) }) score += 50
            if (locationWords.any { lower.contains(it) }) score += 15
            if (Regex("www\\.[a-z0-9-]+\\.[a-z]{2,}").containsMatchIn(lower)) score += 35
            if (Regex("\\d+[.,]\\d{2}").containsMatchIn(text)) score -= 25
            if (Regex("^[\\d\\s/.:-]+$").matches(text)) score -= 40
            if (noiseWords.any { Regex("\\b$it\\b").containsMatchIn(lower) }) score -= 15
            if (text.count { it.isLetter() } < 3) score -= 30
            if (text.length > 40) score -= 10
            if (line.height > medianH * 1.3) score += 15
            if (score > (best?.second ?: 20)) best = text to score
        }
        val raw = best?.first ?: return null
        val url = Regex("(?:www\\.|https?://)?([a-z0-9-]+)\\.(com|de|net|org|co\\.uk|eu|fr|it|es|nl|be|ch|at)", RegexOption.IGNORE_CASE).find(raw)
        val name = if (url != null) url.groupValues[1]
        else raw.replace(Regex("(?i)\\b(GmbH|LLC|Inc|Ltd|Corp|Co\\.?|Company|AG|KG)\\b"), "")
            .replace(Regex("[^\\p{L}0-9 &'.-]"), "")
        return name.trim().split(Regex("\\s+")).take(4).joinToString(" ").trim(' ', '.', '-')
            .ifEmpty { null }
            ?.let { if (it == it.lowercase()) it.replaceFirstChar { c -> c.uppercase() } else it }
    }

    private fun findHeading(lines: List<OcrLine>): String? {
        val maxBottom = lines.maxOf { it.bottom }
        return lines.filter { it.top < maxBottom * 0.4 && it.text.count { c -> c.isLetter() } >= 4 && it.text.length <= 60 }
            .maxByOrNull { it.height }?.text?.trim()
    }
}
