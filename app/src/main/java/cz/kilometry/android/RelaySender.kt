package cz.kilometry.android

import cz.kilometry.core.MailMessage
import cz.kilometry.core.SmtpException
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * Odeslání přehledu přes HTTPS přeposílací službu FormSubmit (formsubmit.co) – bez hesla k e-mailu.
 * Služba přepošle obsah na adresu v URL. Poprvé pošle příjemci e-mail s odkazem „Activate Form“;
 * dokud ho příjemce nepotvrdí, přehled čeká ve frontě a zkouší se znovu.
 */
object RelaySender {
    fun send(url: String, msg: MailMessage) {
        val csv = msg.attachments.firstOrNull()?.let { String(it.bytes, Charsets.UTF_8).removePrefix("﻿") }
        val fields = linkedMapOf(
            "_subject" to msg.subject,
            "_template" to "box",
            "_captcha" to "false",
            "Přehled" to msg.text,
        )
        if (csv != null) fields["Tabulka (CSV, středník)"] = csv
        val body = fields.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }.toByteArray(Charsets.UTF_8)
        val c = try {
            (URL(url).openConnection() as HttpsURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Referer", "https://pracovni-km.app/")
                outputStream.use { it.write(body) }
            }
        } catch (e: Exception) {
            throw SmtpException("Chyba spojení: ${e.message ?: e.javaClass.simpleName}", permanent = false, cause = e)
        }
        try {
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val ok = code in 200..299 && Regex("\"success\"\\s*:\\s*\"?true").containsMatchIn(text)
            if (ok) return
            if (text.contains("activat", true)) {
                throw SmtpException("Odesílání čeká na jednorázové potvrzení v e-mailu příjemce (FormSubmit)", permanent = false)
            }
            throw SmtpException("Přeposílací služba odmítla přehled ($code): ${text.take(200)}",
                permanent = false, afterData = code !in 400..499)
        } catch (e: SmtpException) {
            throw e
        } catch (e: Exception) {
            throw SmtpException("Chyba spojení: ${e.message ?: e.javaClass.simpleName}", permanent = false, afterData = true, cause = e)
        } finally {
            c.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

}
