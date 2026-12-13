package com.example.receiptlocker.data

import org.json.JSONObject

enum class DocType(val label: String) { RECEIPT("Receipt"), DOCUMENT("Document") }

/** One saved PDF and what we know about it. Dates are ISO yyyy-MM-dd strings. */
data class Doc(
    val id: String,
    val title: String,
    val type: DocType,
    val date: String,
    val amount: Double? = null,
    val currency: String? = null,
    val category: String? = null,
    val notes: String = "",
    val pages: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    /** OCR text of the whole document, for search. Null means "not indexed yet". */
    val text: String? = null,
) {
    val amountLabel: String?
        get() = amount?.let { formatMoney(it, currency) }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("type", type.name)
        put("date", date)
        amount?.let { put("amount", it) }
        currency?.let { put("currency", it) }
        category?.let { put("category", it) }
        put("notes", notes)
        put("pages", pages)
        put("createdAt", createdAt)
        text?.let { put("text", it) }
    }

    companion object {
        fun fromJson(o: JSONObject) = Doc(
            id = o.getString("id"),
            title = o.optString("title", "Untitled"),
            type = runCatching { DocType.valueOf(o.optString("type")) }.getOrDefault(DocType.DOCUMENT),
            date = o.optString("date", ""),
            amount = if (o.has("amount")) o.getDouble("amount") else null,
            currency = o.optString("currency").ifEmpty { null },
            category = o.optString("category").ifEmpty { null },
            notes = o.optString("notes", ""),
            pages = o.optInt("pages", 1),
            createdAt = o.optLong("createdAt", 0L),
            text = if (o.has("text")) o.getString("text") else null,
        )
    }
}

val CATEGORIES = listOf(
    "Groceries", "Dining", "Fuel & car", "Travel", "Parking", "Shopping",
    "Health", "Home", "Utilities", "Work", "Other",
)

fun formatMoney(value: Double, currency: String?): String {
    val sym = currency ?: ""
    val num = String.format(java.util.Locale.US, "%,.2f", value)
    return if (sym.length > 1) "$num $sym" else "$sym$num"
}
