package dev.ossavemu.backlog.server

import dev.ossavemu.backlog.core.AppJson
import dev.ossavemu.backlog.core.MAIL_BODY_MAX
import dev.ossavemu.backlog.core.MAIL_RECIPIENTS_MAX
import dev.ossavemu.backlog.core.MAIL_SUBJECT_MAX
import dev.ossavemu.backlog.core.MailLogAccepted
import dev.ossavemu.backlog.core.MailRecord
import dev.ossavemu.backlog.core.MailSecrets
import dev.ossavemu.backlog.core.MailboxAnswer
import dev.ossavemu.backlog.core.MailboxQuestion
import dev.ossavemu.backlog.core.MAILBOX_QUESTION_MAX
import dev.ossavemu.backlog.core.TaskSourceException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.util.concurrent.TimeUnit

private val addresses = ListSerializer(String.serializer())
private const val MAIL_LOG_BATCH_MAX = 200

/**
 * /v1/mail: the archive of mail the phone sent (the phone writes first and syncs here when the Mac is
 * on), and the one-time hand-off of the mail keys from the Mac's Key Vault to the phone.
 */
internal fun Route.mailRoutes(hub: Hub) {
    post("/log") {
        call.requireCaller(PHONE_APP)
        val records = call.receive<List<MailRecord>>()
        if (records.size > MAIL_LOG_BATCH_MAX) throw TaskSourceException("Máximo $MAIL_LOG_BATCH_MAX correos por envío")
        records.forEach { r ->
            if (r.id.isBlank() || r.to.isEmpty() || r.to.size + r.cc.size > MAIL_RECIPIENTS_MAX ||
                r.subject.length > MAIL_SUBJECT_MAX || r.body.length > MAIL_BODY_MAX
            ) throw TaskSourceException("Registro de correo inválido: ${r.id}")
        }
        val stored = withContext(hub.io) {
            val q = hub.hubDb.hubQueries
            hub.hubDb.transactionWithResult {
                records.count { r ->
                    q.mailLogInsert(
                        r.id, r.at, r.from, AppJson.encodeToString(addresses, r.to), AppJson.encodeToString(addresses, r.cc),
                        r.subject, r.body, System.currentTimeMillis(),
                    )
                    q.changes().executeAsOne() > 0
                }
            }
        }
        // Recipients and subject only: the body stays in the archive, not in the audit trail.
        records.forEach { r -> hub.audit.asActor(call.caller()).record("MAIL", "sent", r.to.joinToString(","), "id=${r.id} subject=${r.subject.take(80)}") }
        call.respond(MailLogAccepted(stored))
    }
    get("/log") {
        val limit = call.request.queryParameters["limit"]?.toLongOrNull()?.coerceIn(1, 500) ?: 50
        val rows = withContext(hub.io) { hub.hubDb.hubQueries.mailLogRecent(limit).executeAsList() }
        call.respond(rows.map { MailRecord(it.id, it.at, it.from_addr, AppJson.decodeFromString(addresses, it.to_addrs), AppJson.decodeFromString(addresses, it.cc_addrs), it.subject, it.body) })
    }
    post("/mailbox") {
        call.requireCaller(PHONE_APP)
        val ask = hub.mailbox ?: throw TaskSourceException("El Mac no tiene activada la consulta de correo")
        val q = call.receive<MailboxQuestion>().question.trim()
        if (q.isEmpty() || q.length > MAILBOX_QUESTION_MAX) throw TaskSourceException("Pregunta vacía o demasiado larga")
        val started = System.currentTimeMillis()
        val answer = try {
            ask(q)
        } catch (e: TaskSourceException) {
            hub.audit.asActor(call.caller()).record("MAIL", "mailbox_query", detail = "question_chars=${q.length}", error = e)
            call.respond(io.ktor.http.HttpStatusCode.BadGateway, e.message.orEmpty())
            return@post
        }
        // The question's length and timing, never the question or the answer: they carry mail content.
        hub.audit.asActor(call.caller()).record("MAIL", "mailbox_query", detail = "question_chars=${q.length} answer_chars=${answer.length} ms=${System.currentTimeMillis() - started}")
        call.respond(MailboxAnswer(answer))
    }
    get("/credentials") {
        call.requireCaller(PHONE_APP)
        val keys = hub.mailKeys ?: throw TaskSourceException("El Mac no tiene configurado el correo (variables MAIL_* y HAIKU_* del .env)")
        val secrets = try {
            keys()
        } catch (e: TaskSourceException) {
            hub.audit.asActor(call.caller()).record("MAIL", "credentials", error = e)
            throw e
        }
        hub.audit.asActor(call.caller()).record("MAIL", "credentials", secrets.from, "keys handed to the phone (values never logged)")
        call.respond(secrets)
    }
}

/**
 * Where the mail keys come from, read from the hub's environment. The non-secret parts are plain
 * values; the two secrets are Key Vault references read with the Azure CLI at hand-off time, so they
 * are never written to disk on the Mac.
 */
class MailKeyConfig(
    val haikuEndpoint: String,
    val haikuDeployment: String,
    val haikuKeyVault: String,
    val haikuKeyName: String,
    val tenantId: String,
    val clientId: String,
    val from: String,
    val mailSecretVault: String,
    val mailSecretName: String,
) {
    suspend fun load(): MailSecrets = MailSecrets(
        haikuEndpoint = haikuEndpoint,
        haikuDeployment = haikuDeployment,
        haikuKey = keyVaultSecret(haikuKeyVault, haikuKeyName),
        tenantId = tenantId,
        clientId = clientId,
        clientSecret = keyVaultSecret(mailSecretVault, mailSecretName),
        from = from,
    )

    companion object {
        /** Null unless every variable is set. */
        fun from(env: Map<String, String>): MailKeyConfig? {
            fun v(k: String) = env[k]?.trim()?.takeIf { it.isNotEmpty() }
            return MailKeyConfig(
                haikuEndpoint = v("HAIKU_ENDPOINT") ?: return null,
                haikuDeployment = v("HAIKU_DEPLOYMENT") ?: "claude-haiku-5-5",
                haikuKeyVault = v("HAIKU_KEY_VAULT") ?: return null,
                haikuKeyName = v("HAIKU_KEY_NAME") ?: return null,
                tenantId = v("MAIL_TENANT_ID") ?: return null,
                clientId = v("MAIL_CLIENT_ID") ?: return null,
                from = v("MAIL_FROM") ?: return null,
                mailSecretVault = v("MAIL_SECRET_VAULT") ?: return null,
                mailSecretName = v("MAIL_SECRET_NAME") ?: return null,
            )
        }
    }
}

private val NAME = Regex("^[A-Za-z0-9-]{1,127}$")

/** One secret's value via `az keyvault secret show`; the value only travels through this process's pipe. */
private suspend fun keyVaultSecret(vault: String, name: String): String = withContext(Dispatchers.IO) {
    if (!NAME.matches(vault) || !NAME.matches(name)) throw TaskSourceException("Nombre de Key Vault inválido")
    val p = ProcessBuilder("az", "keyvault", "secret", "show", "--vault-name", vault, "--name", name, "--query", "value", "-o", "tsv")
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    val out = p.inputStream.bufferedReader().readText().trim()
    if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0 || out.isEmpty()) {
        p.destroyForcibly()
        throw TaskSourceException("No se pudo leer $name de $vault (¿az login en el Mac?)")
    }
    out
}
