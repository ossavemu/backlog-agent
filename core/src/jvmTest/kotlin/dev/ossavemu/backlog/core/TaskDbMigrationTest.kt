package dev.ossavemu.backlog.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ossavemu.backlog.db.TaskDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TaskDbMigrationTest {
    /** A database created before photos existed (schema 1) opens, keeps its tasks and gains photos. */
    @Test
    fun version1DatabaseMigratesAndKeepsItsTasks() = runBlocking {
        val file = File.createTempFile("tasks-v1", ".db").apply { deleteOnExit() }
        val url = "jdbc:sqlite:${file.absolutePath}"
        JdbcSqliteDriver(url, Properties()).use { old ->
            old.execute(null, "CREATE TABLE task (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', status TEXT NOT NULL, updated_at INTEGER NOT NULL)", 0)
            old.execute(null, "CREATE TABLE audit (id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, actor TEXT NOT NULL, source TEXT NOT NULL, action TEXT NOT NULL, target TEXT, detail TEXT, outcome TEXT NOT NULL, error TEXT)", 0)
            old.execute(null, "CREATE INDEX audit_at ON audit(at)", 0)
            old.execute(null, "INSERT INTO task VALUES ('t1', 'Tarea vieja', '', 'Por hacer', 1)", 0)
            old.execute(null, "INSERT INTO task VALUES ('t2', 'Tarea cerrada', '', 'Hecho', 2)", 0)
            old.execute(null, "PRAGMA user_version = 1", 0)
        }
        val db = TaskDb(JdbcSqliteDriver(url, Properties(), TaskDb.Schema))
        val source = SqlTaskSource(db, SourceKind.MAC, Dispatchers.IO, compiler = { up ->
            CompiledImage(compiledName(up.filename, ImageSpec.JPEG), ImageSpec.JPEG, 2, 1, byteArrayOf(1, 2, 3), byteArrayOf(4), ImageSpec.JPEG)
        })
        // Schema 4 renamed the done status: old "Hecho" tasks read as Finalizado.
        assertEquals(mapOf("Tarea vieja" to "Por hacer", "Tarea cerrada" to "Finalizado"), source.list().associate { it.title to it.status })
        // Callers that still say "Hecho" are understood.
        assertEquals("Finalizado", source.setStatus("t1", "Hecho").status)
        source.setStatus("t1", "Por hacer")
        val att = source.attach("t1", ImageUpload("foto.heic", "image/heic", byteArrayOf(9)))
        assertEquals("foto.jpg", att.filename)
        assertEquals(listOf(att.id), source.list().single { it.id == "t1" }.attachments.map { it.id })
        assertTrue(source.image(att.id, thumb = true).bytes.contentEquals(byteArrayOf(4)))

        // Schema 3 brought the mail log; it works on a migrated database too.
        val mail = MailLogStore(db, Dispatchers.IO)
        mail.record(MailRecord("m1", 5, "yo@example.com", listOf("ana@example.com"), emptyList(), "Hola", "Texto"), listOf(Recipient("ana@example.com", "Ana")))
        assertEquals(listOf("m1"), mail.unsynced().map { it.id })
    }
}
