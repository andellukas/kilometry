package cz.kilometry.android

import cz.kilometry.BuildConfig
import cz.kilometry.core.SmtpConfig
import cz.kilometry.core.SmtpSecurity
import cz.kilometry.core.Store

/**
 * Firemní přednastavení. Odesílací e-mailový účet se do aplikace vkládá při sestavení
 * (tajné hodnoty v GitHubu: KM_SMTP_HOST, KM_SMTP_USER, KM_SMTP_PASSWORD…) – zaměstnanec nic nenastavuje.
 */
object Settings {
    val EMPLOYER_EMAIL: String = BuildConfig.KM_MAIL_TO
    /** E-mail, který vidí zaměstnanec (firemní adresa). Skutečné odesílání jde přes EMPLOYER_EMAIL. */
    val DISPLAY_EMAIL: String = BuildConfig.KM_MAIL_SHOW.ifBlank { BuildConfig.KM_MAIL_TO }
    val DEFAULT_EMPLOYEE: String = BuildConfig.KM_EMPLOYEE
    /** Účetní, které chodí krátký e-mail se součtem km (z firemního e-mailu, jménem firmy). */
    val ACCOUNTANT: String = BuildConfig.KM_MAIL_ACCOUNTANT
    /** Samotná e-mailová adresa účetní (bez jména) pro zobrazení. */
    val ACCOUNTANT_EMAIL: String = cz.kilometry.core.SmtpConfig.address(BuildConfig.KM_MAIL_ACCOUNTANT)
    val SIGNATURE: String = BuildConfig.KM_SIGNATURE
    /** Narozeniny zaměstnance (pro přání), nebo null. */
    fun birthday(): java.time.LocalDate? = runCatching { java.time.LocalDate.parse(BuildConfig.KM_EMPLOYEE_BIRTHDAY) }.getOrNull()
    /** Přednastavený domov zaměstnance „šířka,délka“ (prázdné = zaměstnanec si ho uloží sám). */
    val PRESET_HOME: Pair<Double, Double>? = BuildConfig.KM_HOME.split(',').mapNotNull { it.trim().toDoubleOrNull() }
        .takeIf { it.size == 2 && it[0] in -90.0..90.0 && it[1] in -180.0..180.0 }?.let { it[0] to it[1] }
    /** Od kterého měsíce se účetní posílá (dřívější měsíce jsou zkušební). */
    val ACCOUNTANT_FROM: java.time.YearMonth? = runCatching { java.time.YearMonth.parse(BuildConfig.KM_ACCOUNTANT_FROM) }.getOrNull()
    /** Datum prvního automatického e-mailu pro účetní (1. den měsíce po prvním ostrém měsíci), nebo null. */
    fun accountantStart(): java.time.LocalDate? = ACCOUNTANT_FROM?.plusMonths(1)?.atDay(1)

    /** Odesílací účet z firemního přednastavení, nebo null, pokud zatím není dodán. */
    @Suppress("UNUSED_PARAMETER")
    fun smtpConfig(store: Store): SmtpConfig? {
        val cfg = SmtpConfig(
            host = BuildConfig.KM_SMTP_HOST,
            port = BuildConfig.KM_SMTP_PORT.toIntOrNull() ?: 465,
            security = if (BuildConfig.KM_SMTP_SECURITY.equals("STARTTLS", true)) SmtpSecurity.STARTTLS else SmtpSecurity.SSL_TLS,
            username = BuildConfig.KM_SMTP_USER,
            // heslo aplikace Google se zobrazuje s mezerami („abcd efgh …“) – ty k němu nepatří
            password = if (BuildConfig.KM_SMTP_HOST.contains("gmail", true)) BuildConfig.KM_SMTP_PASSWORD.replace(" ", "") else BuildConfig.KM_SMTP_PASSWORD,
            from = BuildConfig.KM_MAIL_FROM.ifBlank { BuildConfig.KM_SMTP_USER },
            to = EMPLOYER_EMAIL.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() },
            bccSelf = false,
            fromName = BuildConfig.KM_MAIL_FROM_NAME,
        )
        return if (cfg.isComplete()) cfg else null
    }

    /** Technickou chybu odeslání převede na větu, které rozumí každý. */
    fun plainError(e: String?): String = when {
        e == null -> "Odešle se, jakmile to půjde."
        e.contains("není nastaveno", true) -> "Firma ještě nedokončila nastavení odesílání – přehled odejde hned potom."
        e.contains("Přihlášení", true) || e.contains("535") -> "Odesílací e-mail firmy nepřijal heslo. Dejte prosím vědět v kanceláři."
        e.contains("spojení", true) || e.contains("connect", true) || e.contains("host", true) -> "Telefon nemá internet. Odešle se, jakmile bude připojení."
        else -> "Zkusí se to znovu automaticky. Kdyby to trvalo déle než den, dejte vědět v kanceláři."
    }
}
