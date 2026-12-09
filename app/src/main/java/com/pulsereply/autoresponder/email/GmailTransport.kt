package com.pulsereply.autoresponder.email

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class ImapHeaderCandidate(
    val uid: Long,
    val fromName: String,
    val fromEmail: String,
    val subject: String,
    val messageId: String,
    val references: String,
    val dateMs: Long
)

object GmailTransport {

    private const val SMTP_HOST = "smtp.gmail.com"
    private const val SMTP_PORT = 465
    private const val IMAP_HOST = "imap.gmail.com"
    private const val IMAP_PORT = 993
    private const val TIMEOUT_MS = 12_000

    suspend fun testConnection(email: String, rawPass: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanEmail = email.trim()
        val cleanPass = rawPass.replace("\\s+".toRegex(), "")
        if (cleanEmail.isEmpty() || cleanPass.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Email and App Password are required"))
        }

        // 1. Test IMAP read-only login
        val imapCheck = runCatching {
            openTlsSocket(IMAP_HOST, IMAP_PORT).use { socket ->
                val reader = BufferedInputStream(socket.inputStream)
                val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
                readImapLine(reader) // greeting
                sendImapCmd(writer, "T1 LOGIN ${imapQuote(cleanEmail)} ${imapQuote(cleanPass)}")
                expectImapOk(reader, "T1")
                sendImapCmd(writer, "T2 EXAMINE INBOX")
                expectImapOk(reader, "T2")
                sendImapCmd(writer, "T3 LOGOUT")
            }
        }
        if (imapCheck.isFailure) {
            return@withContext Result.failure(
                IllegalStateException("IMAP failed: ${imapCheck.exceptionOrNull()?.message}")
            )
        }

        // 2. Test SMTP auth
        val smtpCheck = runCatching {
            openTlsSocket(SMTP_HOST, SMTP_PORT).use { socket ->
                val reader = BufferedInputStream(socket.inputStream)
                val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
                expectSmtpCode(reader, 220)
                sendSmtpLine(writer, "EHLO pulsereply.local")
                expectSmtpCode(reader, 250)
                val authToken = Base64.encodeToString(
                    "\u0000$cleanEmail\u0000$cleanPass".toByteArray(Charsets.UTF_8),
                    Base64.NO_WRAP
                )
                sendSmtpLine(writer, "AUTH PLAIN $authToken")
                expectSmtpCode(reader, 235)
                sendSmtpLine(writer, "QUIT")
            }
        }
        if (smtpCheck.isFailure) {
            return@withContext Result.failure(
                IllegalStateException("SMTP failed: ${smtpCheck.exceptionOrNull()?.message}")
            )
        }

        Result.success("IMAP + SMTP verified for $cleanEmail")
    }

    suspend fun fetchRecentHeaders(
        email: String,
        appPassword: String,
        maxCount: Int = 8
    ): Result<List<ImapHeaderCandidate>> = withContext(Dispatchers.IO) {
        runCatching {
            openTlsSocket(IMAP_HOST, IMAP_PORT).use { socket ->
                val reader = BufferedInputStream(socket.inputStream)
                val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))

                readImapLine(reader) // * OK
                sendImapCmd(writer, "A1 LOGIN ${imapQuote(email)} ${imapQuote(appPassword)}")
                expectImapOk(reader, "A1")

                sendImapCmd(writer, "A2 EXAMINE INBOX")
                expectImapOk(reader, "A2")

                // Prefer UNSEEN; fallback to ALL if already marked seen
                sendImapCmd(writer, "A3 UID SEARCH UNSEEN")
                var uids = readSearchUids(reader, "A3")
                if (uids.isEmpty()) {
                    sendImapCmd(writer, "A4 UID SEARCH ALL")
                    uids = readSearchUids(reader, "A4")
                }

                val targetUids = uids.takeLast(maxCount)
                if (targetUids.isEmpty()) {
                    sendImapCmd(writer, "A9 LOGOUT")
                    return@runCatching emptyList()
                }

                val uidRange = targetUids.joinToString(",")
                sendImapCmd(
                    writer,
                    "A5 UID FETCH $uidRange (BODY.PEEK[HEADER.FIELDS (FROM SUBJECT MESSAGE-ID REFERENCES DATE)])"
                )
                val headers = readFetchHeaders(reader, "A5")
                sendImapCmd(writer, "A9 LOGOUT")
                headers.sortedByDescending { it.uid }
            }
        }
    }

    suspend fun sendThreadedReply(
        fromEmail: String,
        appPassword: String,
        toEmail: String,
        subject: String,
        body: String,
        inReplyTo: String?,
        references: String?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            openTlsSocket(SMTP_HOST, SMTP_PORT).use { socket ->
                val reader = BufferedInputStream(socket.inputStream)
                val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))

                expectSmtpCode(reader, 220)
                sendSmtpLine(writer, "EHLO pulsereply.local")
                expectSmtpCode(reader, 250)

                val authToken = Base64.encodeToString(
                    "\u0000$fromEmail\u0000$appPassword".toByteArray(Charsets.UTF_8),
                    Base64.NO_WRAP
                )
                sendSmtpLine(writer, "AUTH PLAIN $authToken")
                expectSmtpCode(reader, 235)

                sendSmtpLine(writer, "MAIL FROM:<$fromEmail>")
                expectSmtpCode(reader, 250)

                sendSmtpLine(writer, "RCPT TO:<$toEmail>")
                expectSmtpCode(reader, 250)

                sendSmtpLine(writer, "DATA")
                expectSmtpCode(reader, 354)

                val replySubject = if (subject.trim().lowercase().startsWith("re:")) {
                    subject.trim()
                } else {
                    "Re: ${subject.trim()}"
                }
                val dateFmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US)
                val rfcDate = dateFmt.format(Date())

                val sb = StringBuilder()
                sb.append("From: <").append(fromEmail).append(">\r\n")
                sb.append("To: <").append(toEmail).append(">\r\n")
                sb.append("Subject: ").append(encodeHeaderIfNonAscii(replySubject)).append("\r\n")
                sb.append("Date: ").append(rfcDate).append("\r\n")
                if (!inReplyTo.isNullOrBlank()) {
                    sb.append("In-Reply-To: ").append(inReplyTo.trim()).append("\r\n")
                    val refChain = listOfNotNull(
                        references?.trim()?.takeIf { it.isNotEmpty() },
                        inReplyTo.trim()
                    ).joinToString(" ")
                    sb.append("References: ").append(refChain).append("\r\n")
                }
                sb.append("MIME-Version: 1.0\r\n")
                sb.append("Content-Type: text/plain; charset=UTF-8\r\n")
                sb.append("Content-Transfer-Encoding: 8bit\r\n")
                sb.append("\r\n")

                // Normalize line endings and dot-stuff per RFC 5321
                val normalizedBody = body.replace("\r\n", "\n").replace("\r", "\n")
                for (line in normalizedBody.split("\n")) {
                    if (line.startsWith(".")) sb.append('.')
                    sb.append(line).append("\r\n")
                }
                sb.append(".\r\n")

                writer.write(sb.toString())
                writer.flush()
                expectSmtpCode(reader, 250)

                sendSmtpLine(writer, "QUIT")
            }
            Unit
        }
    }

    private fun openTlsSocket(host: String, port: Int): SSLSocket {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        return (factory.createSocket(host, port) as SSLSocket).apply {
            soTimeout = TIMEOUT_MS
            startHandshake()
        }
    }

    private fun sendSmtpLine(writer: BufferedWriter, line: String) {
        writer.write(line)
        writer.write("\r\n")
        writer.flush()
    }

    private fun expectSmtpCode(reader: BufferedInputStream, expected: Int) {
        while (true) {
            val line = readImapLine(reader)
                ?: throw IllegalStateException("SMTP closed unexpectedly")
            if (line.length >= 3) {
                val code = line.substring(0, 3).toIntOrNull()
                val continues = line.length >= 4 && line[3] == '-'
                if (!continues) {
                    if (code != expected) {
                        throw IllegalStateException("Expected $expected, got: $line")
                    }
                    return
                }
            }
        }
    }

    private fun sendImapCmd(writer: BufferedWriter, cmd: String) {
        writer.write(cmd)
        writer.write("\r\n")
        writer.flush()
    }

    private fun expectImapOk(reader: BufferedInputStream, tag: String) {
        while (true) {
            val line = readImapLine(reader) ?: throw IllegalStateException("IMAP closed unexpectedly")
            if (line.startsWith("$tag ")) {
                if (!line.startsWith("$tag OK", ignoreCase = true)) {
                    throw IllegalStateException(line)
                }
                return
            }
        }
    }

    private fun readSearchUids(reader: BufferedInputStream, tag: String): List<Long> {
        val result = ArrayList<Long>()
        while (true) {
            val line = readImapLine(reader) ?: throw IllegalStateException("IMAP closed unexpectedly")
            if (line.startsWith("* SEARCH", ignoreCase = true)) {
                val parts = line.substring(8).trim().split(" ")
                for (p in parts) {
                    p.trim().toLongOrNull()?.let { result.add(it) }
                }
            } else if (line.startsWith("$tag ")) {
                if (!line.startsWith("$tag OK", ignoreCase = true)) {
                    throw IllegalStateException(line)
                }
                return result
            }
        }
    }

    private fun readFetchHeaders(reader: BufferedInputStream, tag: String): List<ImapHeaderCandidate> {
        val list = ArrayList<ImapHeaderCandidate>()
        while (true) {
            val line = readImapLine(reader) ?: throw IllegalStateException("IMAP closed unexpectedly")
            if (line.startsWith("$tag ")) {
                if (!line.startsWith("$tag OK", ignoreCase = true)) {
                    throw IllegalStateException(line)
                }
                return list
            }
            if (line.startsWith("* ") && line.contains("FETCH", ignoreCase = true)) {
                val uidMatch = Regex("UID\\s+(\\d+)", RegexOption.IGNORE_CASE).find(line)
                val uid = uidMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val litMatch = Regex("\\{(\\d+)\\}$").find(line)
                val literalLen = litMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                if (literalLen > 0) {
                    val rawBytes = readExactBytes(reader, literalLen)
                    val headerText = String(rawBytes, Charsets.UTF_8)
                    // Consume trailing ")" line
                    readImapLine(reader)
                    parseHeaderBlock(uid, headerText)?.let { list.add(it) }
                }
            }
        }
    }

    private fun parseHeaderBlock(uid: Long, raw: String): ImapHeaderCandidate? {
        // Unfold RFC-2822 continuation lines
        val unfolded = raw.replace("\r\n ", " ").replace("\r\n\t", " ")
        val headers = HashMap<String, String>()
        for (line in unfolded.split("\r\n")) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                val k = line.substring(0, colon).trim().lowercase()
                val v = line.substring(colon + 1).trim()
                headers[k] = v
            }
        }
        val rawFrom = headers["from"] ?: return null
        val (fromName, fromEmail) = parseAddress(decodeRfc2047(rawFrom))
        if (fromEmail.isEmpty()) return null
        val subject = decodeRfc2047(headers["subject"].orEmpty())
        val messageId = headers["message-id"].orEmpty().trim()
        val references = headers["references"].orEmpty().trim()
        val dateMs = parseRfc2822Date(headers["date"].orEmpty())

        return ImapHeaderCandidate(
            uid = uid,
            fromName = fromName,
            fromEmail = fromEmail,
            subject = subject,
            messageId = messageId,
            references = references,
            dateMs = dateMs
        )
    }

    private fun parseAddress(fromHeader: String): Pair<String, String> {
        val angleMatch = Regex("^(.*)<([^<>]+@[^<>]+)>\\s*$").find(fromHeader.trim())
        if (angleMatch != null) {
            val name = angleMatch.groupValues[1].trim().trim('"')
            val email = angleMatch.groupValues[2].trim().lowercase()
            return (name.ifEmpty { email.substringBefore('@') }) to email
        }
        val bareEmail = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}").find(fromHeader)?.value
        if (bareEmail != null) {
            val lower = bareEmail.lowercase()
            return lower.substringBefore('@') to lower
        }
        return "" to ""
    }

    private fun decodeRfc2047(input: String): String {
        if (!input.contains("=?")) return input
        val regex = Regex("=\\?([^?]+)\\?([BQbq])\\?([^?]+)\\?=")
        return regex.replace(input) { m ->
            val charsetName = m.groupValues[1]
            val encoding = m.groupValues[2].uppercase()
            val payload = m.groupValues[3]
            runCatching {
                val cs = charset(charsetName)
                when (encoding) {
                    "B" -> String(Base64.decode(payload, Base64.DEFAULT), cs)
                    "Q" -> decodeQuotedPrintableWord(payload, cs)
                    else -> m.value
                }
            }.getOrDefault(m.value)
        }
    }

    private fun decodeQuotedPrintableWord(text: String, cs: java.nio.charset.Charset): String {
        val baos = ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '_') {
                baos.write(' '.code)
                i++
            } else if (ch == '=' && i + 2 < text.length) {
                val hex = text.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    baos.write(hex)
                    i += 3
                } else {
                    baos.write(ch.code)
                    i++
                }
            } else {
                baos.write(ch.code)
                i++
            }
        }
        return String(baos.toByteArray(), cs)
    }

    private fun parseRfc2822Date(raw: String): Long {
        if (raw.isBlank()) return 0L
        val cleaned = raw.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "").trim()
        val formats = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "dd MMM yyyy HH:mm:ss Z",
            "EEE, d MMM yyyy HH:mm:ss Z",
            "d MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss z"
        )
        for (pattern in formats) {
            val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val parsed = runCatching { sdf.parse(cleaned)?.time }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    private fun encodeHeaderIfNonAscii(text: String): String {
        if (text.all { it.code in 32..126 }) return text
        val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "=?UTF-8?B?$b64?="
    }

    private fun imapQuote(value: String): String =
        "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

    private fun readImapLine(reader: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        while (true) {
            val b = reader.read()
            if (b == -1) return if (baos.size() == 0) null else String(baos.toByteArray(), Charsets.UTF_8)
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            baos.write(b)
        }
    }

    private fun readExactBytes(reader: BufferedInputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = reader.read(buf, offset, count - offset)
            if (n <= 0) break
            offset += n
        }
        return buf
    }
}
