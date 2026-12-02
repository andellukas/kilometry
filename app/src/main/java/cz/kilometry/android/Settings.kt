package cz.kilometry.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import cz.kilometry.core.Keys
import cz.kilometry.core.SmtpConfig
import cz.kilometry.core.SmtpSecurity
import cz.kilometry.core.Store
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Heslo k e-mailu je šifrováno klíčem v systémovém úložišti klíčů Android (klíč nelze z telefonu vyjmout). */
object Secrets {
    private const val ALIAS = "kilometry_smtp"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String? = try {
        val all = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }
}

data class MailProvider(val name: String, val host: String, val port: Int, val security: SmtpSecurity, val note: String)

object Settings {
    val PROVIDERS = listOf(
        MailProvider("Seznam.cz / Email.cz", "smtp.seznam.cz", 465, SmtpSecurity.SSL_TLS, "Přihlašovací jméno je celá e-mailová adresa."),
        MailProvider("Gmail", "smtp.gmail.com", 465, SmtpSecurity.SSL_TLS, "Je nutné „heslo aplikace“ (účet Google → Zabezpečení → Dvoufázové ověření → Hesla aplikací)."),
        MailProvider("Microsoft 365 / Outlook", "smtp.office365.com", 587, SmtpSecurity.STARTTLS, "Organizace musí mít povoleno „SMTP AUTH“ pro schránku."),
        MailProvider("Centrum.cz / Atlas.cz", "smtp.centrum.cz", 465, SmtpSecurity.SSL_TLS, "Přihlašovací jméno je celá e-mailová adresa."),
        MailProvider("Firemní / jiný server", "", 465, SmtpSecurity.SSL_TLS, "Údaje získáte od správce IT."),
    )

    fun smtpConfig(store: Store): SmtpConfig? {
        val host = store.get(Keys.SMTP_HOST)?.trim().orEmpty()
        val pass = store.get(Keys.SMTP_PASSWORD_ENC)?.let { Secrets.decrypt(it) } ?: return null
        val cfg = SmtpConfig(
            host = host,
            port = store.get(Keys.SMTP_PORT)?.toIntOrNull() ?: 465,
            security = runCatching { SmtpSecurity.valueOf(store.get(Keys.SMTP_SECURITY) ?: "SSL_TLS") }.getOrDefault(SmtpSecurity.SSL_TLS),
            username = store.get(Keys.SMTP_USER)?.trim().orEmpty(),
            password = pass,
            from = store.get(Keys.MAIL_FROM)?.trim().orEmpty(),
            to = parseRecipients(store.get(Keys.MAIL_TO).orEmpty()),
            bccSelf = store.get(Keys.BCC_SELF) != "0",
        )
        return if (cfg.isComplete()) cfg else null
    }

    fun parseRecipients(s: String): List<String> =
        s.split(',', ';', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    fun isValidEmail(s: String) = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$").matches(s.trim())
}
