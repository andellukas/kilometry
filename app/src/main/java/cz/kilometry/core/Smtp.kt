package cz.kilometry.core

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class SmtpSecurity { SSL_TLS, STARTTLS }

data class SmtpConfig(
    val host: String,
    val port: Int,
    val security: SmtpSecurity,
    val username: String,
    val password: String,
    /** Adresa odesílatele (zaměstnanec). */
    val from: String,
    /** Příjemci (zaměstnavatel), alespoň jeden. */
    val to: List<String>,
    /** Skrytá kopie odesílateli – zaměstnanec má doklad o odeslání. */
    val bccSelf: Boolean = true,
    /** Viditelná kopie (Cc) – příjemci ji v hlavičce vidí. */
    val cc: List<String> = emptyList(),
    /** Zobrazované jméno odesílatele (např. název firmy). */
    val fromName: String = "",
) {
    companion object {
        /** „Jméno Příjmení <adresa@x.cz>“ → „adresa@x.cz“; samotná adresa zůstane beze změny. */
        fun address(s: String): String = if (s.contains('<')) s.substringAfter('<').substringBefore('>').trim() else s.trim()
        fun displayName(s: String): String = if (s.contains('<')) s.substringBefore('<').trim().trim('"') else ""
    }

    fun isComplete(): Boolean = host.isNotBlank() && port in 1..65535 && from.contains('@') &&
        to.isNotEmpty() && to.all { it.contains('@') } && username.isNotBlank() && password.isNotEmpty()
}

data class Attachment(val fileName: String, val mimeType: String, val bytes: ByteArray)

data class MailMessage(
    val subject: String,
    val text: String,
    val html: String?,
    val attachments: List<Attachment>,
    val messageId: String,
    val date: ZonedDateTime,
)

class SmtpException(
    message: String,
    /** Chyba, kterou opakování nevyřeší (např. odmítnuté heslo). Přesto se zkouší znovu s delším odstupem. */
    val permanent: Boolean,
    /** Spojení selhalo až po odeslání obsahu – server zprávu možná přijal. */
    val afterData: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)

object Mime {
    private const val CRLF = "\r\n"

    /** RFC 2047 kódování záhlaví (UTF-8, base64), rozdělené tak, aby se nerozdělil vícebajtový znak. */
    fun encodeHeader(s: String): String {
        if (s.all { it.code in 32..126 }) return s
        val words = ArrayList<String>()
        val sb = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val chunk = String(Character.toChars(cp))
            val n = chunk.toByteArray(StandardCharsets.UTF_8).size
            if (bytes + n > 42) {
                words += sb.toString(); sb.setLength(0); bytes = 0
            }
            sb.append(chunk); bytes += n
            i += Character.charCount(cp)
        }
        if (sb.isNotEmpty()) words += sb.toString()
        return words.joinToString("$CRLF ") {
            "=?UTF-8?B?" + Base64.getEncoder().encodeToString(it.toByteArray(StandardCharsets.UTF_8)) + "?="
        }
    }

    fun base64Lines(bytes: ByteArray): String =
        Base64.getMimeEncoder(76, CRLF.toByteArray()).encodeToString(bytes)

    fun build(cfg: SmtpConfig, msg: MailMessage): String {
        val seed = msg.messageId.hashCode().toUInt().toString(16)
        val mixed = "=_mix_$seed"
        val alt = "=_alt_$seed"
        val sb = StringBuilder()
        fun mailbox(name: String, addr: String) = if (name.isBlank()) addr else "${encodeHeader(name)} <$addr>"
        sb.append("From: ").append(mailbox(cfg.fromName, cfg.from)).append(CRLF)
        sb.append("To: ").append(cfg.to.joinToString(", ") { mailbox(SmtpConfig.displayName(it), SmtpConfig.address(it)) }).append(CRLF)
        if (cfg.cc.isNotEmpty()) sb.append("Cc: ").append(cfg.cc.joinToString(", ") { mailbox(SmtpConfig.displayName(it), SmtpConfig.address(it)) }).append(CRLF)
        sb.append("Subject: ").append(encodeHeader(msg.subject)).append(CRLF)
        sb.append("Date: ").append(DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US).format(msg.date)).append(CRLF)
        sb.append("Message-ID: <").append(msg.messageId).append(">").append(CRLF)
        sb.append("MIME-Version: 1.0").append(CRLF)
        sb.append("Content-Type: multipart/mixed; boundary=\"").append(mixed).append("\"").append(CRLF)
        sb.append(CRLF)
        sb.append("This is a multi-part message in MIME format.").append(CRLF)
        sb.append("--").append(mixed).append(CRLF)
        if (msg.html != null) {
            sb.append("Content-Type: multipart/alternative; boundary=\"").append(alt).append("\"").append(CRLF).append(CRLF)
            sb.append("--").append(alt).append(CRLF)
            part(sb, "text/plain; charset=UTF-8", null, msg.text.toByteArray(StandardCharsets.UTF_8))
            sb.append("--").append(alt).append(CRLF)
            part(sb, "text/html; charset=UTF-8", null, msg.html.toByteArray(StandardCharsets.UTF_8))
            sb.append("--").append(alt).append("--").append(CRLF)
        } else {
            part(sb, "text/plain; charset=UTF-8", null, msg.text.toByteArray(StandardCharsets.UTF_8))
        }
        for (a in msg.attachments) {
            sb.append("--").append(mixed).append(CRLF)
            part(sb, "${a.mimeType}; name=\"${a.fileName}\"", "attachment; filename=\"${a.fileName}\"", a.bytes)
        }
        sb.append("--").append(mixed).append("--").append(CRLF)
        return sb.toString()
    }

    private fun part(sb: StringBuilder, type: String, disposition: String?, body: ByteArray) {
        sb.append("Content-Type: ").append(type).append(CRLF)
        sb.append("Content-Transfer-Encoding: base64").append(CRLF)
        if (disposition != null) sb.append("Content-Disposition: ").append(disposition).append(CRLF)
        sb.append(CRLF)
        sb.append(base64Lines(body)).append(CRLF)
    }
}

/**
 * Minimalistický SMTP klient bez externích knihoven. Vyžaduje vždy šifrované spojení
 * (implicitní TLS na portu 465 nebo STARTTLS na portu 587) a ověřuje certifikát i jméno serveru.
 */
class SmtpClient(
    private val sslFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    /** Dodatečné ověření jména serveru (na Androidu výchozí HostnameVerifier systému). */
    private val hostnameVerifier: HostnameVerifier? = null,
    private val timeoutMs: Int = 30_000,
) {
    private class Reply(val code: Int, val lines: List<String>) {
        val text get() = lines.joinToString(" | ")
    }

    fun send(cfg: SmtpConfig, msg: MailMessage) {
        if (!cfg.isComplete()) throw SmtpException("Odesílání e-mailu není kompletně nastaveno", permanent = true)
        var afterData = false
        var socket: Socket? = null
        try {
            socket = when (cfg.security) {
                SmtpSecurity.SSL_TLS -> {
                    val raw = Socket()
                    raw.connect(InetSocketAddress(cfg.host, cfg.port), timeoutMs)
                    tls(raw, cfg.host, cfg.port)
                }
                SmtpSecurity.STARTTLS -> Socket().also { it.connect(InetSocketAddress(cfg.host, cfg.port), timeoutMs) }
            }
            socket.soTimeout = timeoutMs
            var io = Io(socket)
            expect(io.read(), 220, "uvítání serveru")
            var ehlo = io.cmd("EHLO ${heloName(socket)}")
            expect(ehlo, 250, "EHLO")
            if (cfg.security == SmtpSecurity.STARTTLS) {
                if (ehlo.lines.none { it.uppercase(Locale.ROOT).startsWith("STARTTLS") }) {
                    throw SmtpException("Server nepodporuje šifrování STARTTLS", permanent = true)
                }
                expect(io.cmd("STARTTLS"), 220, "STARTTLS")
                socket = tls(socket, cfg.host, cfg.port)
                socket.soTimeout = timeoutMs
                io = Io(socket)
                ehlo = io.cmd("EHLO ${heloName(socket)}")
                expect(ehlo, 250, "EHLO")
            }
            val auth = ehlo.lines.firstOrNull { it.uppercase(Locale.ROOT).startsWith("AUTH") }?.uppercase(Locale.ROOT) ?: ""
            val r = if (auth.contains("PLAIN") || !auth.contains("LOGIN")) {
                val token = b64("\u0000${cfg.username}\u0000${cfg.password}")
                io.cmd("AUTH PLAIN $token", secret = true)
            } else {
                expect(io.cmd("AUTH LOGIN"), 334, "AUTH LOGIN")
                expect(io.cmd(b64(cfg.username), secret = true), 334, "AUTH LOGIN")
                io.cmd(b64(cfg.password), secret = true)
            }
            if (r.code != 235) {
                throw SmtpException("Přihlášení k e-mailovému serveru odmítnuto (${r.code}). Zkontrolujte jméno a heslo.", permanent = r.code in 500..599)
            }
            expect(io.cmd("MAIL FROM:<${cfg.from}>"), 250, "MAIL FROM")
            val rcpts = (cfg.to.map { SmtpConfig.address(it) } + cfg.cc.map { SmtpConfig.address(it) } + if (cfg.bccSelf) listOf(cfg.from) else emptyList()).distinctBy { it.lowercase(Locale.ROOT) }
            for (rc in rcpts) {
                val rr = io.cmd("RCPT TO:<$rc>")
                if (rr.code != 250 && rr.code != 251) {
                    throw SmtpException("Server odmítl příjemce $rc (${rr.code} ${rr.text})", permanent = rr.code in 500..599)
                }
            }
            expect(io.cmd("DATA"), 354, "DATA")
            val data = Mime.build(cfg, msg)
            io.writeData(data)
            afterData = true
            expect(io.read(), 250, "přijetí zprávy")
            afterData = false
            try { io.cmd("QUIT") } catch (_: Exception) { }
        } catch (e: SmtpException) {
            throw e
        } catch (e: java.io.IOException) {
            throw SmtpException("Chyba spojení: ${e.message ?: e.javaClass.simpleName}", permanent = false, afterData = afterData, cause = e)
        } finally {
            try { socket?.close() } catch (_: Exception) { }
        }
    }

    private fun tls(raw: Socket, host: String, port: Int): SSLSocket {
        val s = sslFactory.createSocket(raw, host, port, true) as SSLSocket
        val p = s.sslParameters
        p.endpointIdentificationAlgorithm = "HTTPS"
        s.sslParameters = p
        s.soTimeout = timeoutMs
        s.startHandshake()
        val hv = hostnameVerifier
        if (hv != null && !hv.verify(host, s.session)) {
            s.close()
            throw SmtpException("Certifikát serveru neodpovídá jménu $host", permanent = true)
        }
        return s
    }

    private fun heloName(s: Socket): String {
        val a = s.localAddress
        return if (a is java.net.Inet6Address) "[IPv6:${a.hostAddress?.substringBefore('%')}]" else "[${a.hostAddress}]"
    }

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(StandardCharsets.UTF_8))

    private fun expect(r: Reply, code: Int, what: String) {
        if (r.code != code) {
            throw SmtpException("Server odmítl krok „$what“: ${r.code} ${r.text}", permanent = r.code in 500..599)
        }
    }

    private class Io(socket: Socket) {
        private val input = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
        private val out: OutputStream = socket.getOutputStream()

        fun read(): Reply {
            val lines = ArrayList<String>()
            while (true) {
                val line = input.readLine() ?: throw java.io.EOFException("Server ukončil spojení")
                if (line.length < 3) throw java.io.IOException("Neplatná odpověď serveru: $line")
                val code = line.substring(0, 3).toIntOrNull() ?: throw java.io.IOException("Neplatná odpověď serveru: $line")
                lines += if (line.length > 4) line.substring(4) else ""
                if (line.length == 3 || line[3] == ' ') return Reply(code, lines)
            }
        }

        @Suppress("UNUSED_PARAMETER")
        fun cmd(c: String, secret: Boolean = false): Reply {
            out.write((c + "\r\n").toByteArray(StandardCharsets.UTF_8))
            out.flush()
            return read()
        }

        /** Odešle tělo zprávy s „dot-stuffing“ a ukončovací tečkou. */
        fun writeData(data: String) {
            val sb = StringBuilder(data.length + 64)
            for (line in data.removeSuffix("\r\n").split("\r\n")) {
                if (line.startsWith(".")) sb.append('.')
                sb.append(line).append("\r\n")
            }
            sb.append(".\r\n")
            out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
            out.flush()
        }
    }
}
