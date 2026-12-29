package de.rea.scanpilot.ocr

import android.content.Intent
import android.provider.ContactsContract

data class ContactCard(
    val name: String = "",
    val company: String = "",
    val jobTitle: String = "",
    val phones: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
    val websites: List<String> = emptyList(),
    val address: String = "",
) {
    /** Öffnet den System-Dialog „Kontakt anlegen“ – keine Kontakte-Berechtigung nötig. */
    fun toInsertIntent(): Intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
        type = ContactsContract.RawContacts.CONTENT_TYPE
        putExtra(ContactsContract.Intents.Insert.NAME, name)
        putExtra(ContactsContract.Intents.Insert.COMPANY, company)
        putExtra(ContactsContract.Intents.Insert.JOB_TITLE, jobTitle)
        listOf(
            ContactsContract.Intents.Insert.PHONE,
            ContactsContract.Intents.Insert.SECONDARY_PHONE,
            ContactsContract.Intents.Insert.TERTIARY_PHONE,
        ).zip(phones).forEach { (key, value) -> putExtra(key, value) }
        listOf(
            ContactsContract.Intents.Insert.EMAIL,
            ContactsContract.Intents.Insert.SECONDARY_EMAIL,
            ContactsContract.Intents.Insert.TERTIARY_EMAIL,
        ).zip(emails).forEach { (key, value) -> putExtra(key, value) }
        if (address.isNotBlank()) putExtra(ContactsContract.Intents.Insert.POSTAL, address)
        if (websites.isNotEmpty()) putExtra(ContactsContract.Intents.Insert.NOTES, websites.joinToString("\n"))
    }
}

/** Heuristische Zerlegung des OCR-Texts einer Visitenkarte in Kontaktfelder. */
object BusinessCardParser {
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val url = Regex("""(?i)\b((https?://)?(www\.)?[a-z0-9-]+(\.[a-z0-9-]+)*\.(de|com|net|org|io|eu|at|ch|info|biz|co|app|dev)(/\S*)?)\b""")
    private val phone = Regex("""(?:\+|\(?0)[\d\s()/.\-]{6,}\d""")
    private val zip = Regex("""\b\d{4,5}\s+\p{L}""")
    private val street = Regex("""(?i)(str\.|straße|strasse|weg|platz|allee|gasse|ring|damm|street|road|avenue)\s*\d""")
    private val companyHint = Regex("""(?i)\b(gmbh|ag|kg|ug|ohg|e\.\s?k\.|se|inc\.?|ltd\.?|llc|corp\.?|co\.|gbr|holding|group|gruppe)\b""")
    private val titleHint = Regex(
        """(?i)\b(\p{L}+(?:leiter|berater|ingenieur|entwickler|assistent|referent|manager)\w*|geschäftsführer\w*|inhaber\w*|ceo|cto|cfo|coo|manager\w*|director|direktor\w*|leiter\w*|head|engineer|ingenieur\w*|berater\w*|consultant|vertrieb|sales|developer|entwickler\w*|referent\w*|partner\w*|assistent\w*|prokurist\w*|founder|gründer\w*|architekt\w*|designer\w*|steuerberater\w*|rechtsanwalt|rechtsanwältin)\b""",
    )
    private val labelPrefix = Regex("""(?i)^(tel|telefon|phone|mobil|mobile|handy|fax|e-?mail|mail|web|www)\.?\s*[:.]?\s*""")

    fun parse(text: String): ContactCard {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val used = mutableSetOf<Int>()

        val emails = email.findAll(text).map { it.value }.distinct().toList()
        val phones = lines.flatMapIndexed { idx, line ->
            if (line.contains("fax", ignoreCase = true)) return@flatMapIndexed emptyList()
            phone.findAll(line).map { it.value.trim() }
                .filter { p -> p.count { it.isDigit() } >= 7 }
                .toList()
                .also { if (it.isNotEmpty()) used += idx }
        }.distinct()
        val emailDomains = emails.map { it.substringAfter('@').lowercase() }.toSet()
        val websites = url.findAll(text.replace(email, " ")).map { it.value }
            .filter { site -> emailDomains.none { site.lowercase() == it } || site.startsWith("www", true) }
            .distinct().toList()

        lines.forEachIndexed { idx, line ->
            if (email.containsMatchIn(line) || url.containsMatchIn(line) || labelPrefix.containsMatchIn(line)) used += idx
        }

        val addressParts = mutableListOf<String>()
        lines.forEachIndexed { idx, line ->
            if (idx !in used && (street.containsMatchIn(line) || zip.containsMatchIn(line))) {
                addressParts += line
                used += idx
            }
        }

        val company = lines.indices.firstOrNull { it !in used && companyHint.containsMatchIn(lines[it]) }
            ?.also { used += it }?.let { lines[it] }.orEmpty()
        // Erst den Namen (ohne Berufsbezeichnung), dann die Position bestimmen.
        val name = lines.indices.firstOrNull { it !in used && looksLikeName(lines[it]) && !titleHint.containsMatchIn(lines[it]) }
            ?.also { used += it }?.let { lines[it] }.orEmpty()
        val jobTitle = lines.indices.firstOrNull { it !in used && titleHint.containsMatchIn(lines[it]) }
            ?.also { used += it }?.let { lines[it] }.orEmpty()

        return ContactCard(
            name = name,
            company = company.ifEmpty { lines.indices.firstOrNull { it !in used }?.let { lines[it] }.orEmpty() },
            jobTitle = jobTitle,
            phones = phones,
            emails = emails,
            websites = websites,
            address = addressParts.joinToString(", "),
        )
    }

    private fun looksLikeName(line: String): Boolean {
        val words = line.replace(Regex("""(?i)\b(dr|prof|dipl|ing|mba)\.?""" ), "").trim().split(Regex("""\s+"""))
        if (words.size !in 2..4) return false
        if (line.any { it.isDigit() || it == '@' }) return false
        return words.all { w -> w.firstOrNull()?.isUpperCase() == true && w.drop(1).all { it.isLetter() || it == '-' || it == '.' } }
    }
}
