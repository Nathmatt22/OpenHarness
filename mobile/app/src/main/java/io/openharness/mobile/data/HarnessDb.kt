package io.openharness.mobile.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.util.UUID

/** Local SQLite store. Same schema as the desktop build (minus better-sqlite3). */
class HarnessDb(private val appContext: Context) : SQLiteOpenHelper(appContext, "openharness.sqlite", null, 7) {

    /**
     * Attachment payloads (base64 images/PDFs) live here, not in the database:
     * Android refuses to read a SQLite row larger than its CursorWindow
     * (~2 MB), which used to crash the chat as soon as a photo was attached.
     */
    private val attachmentsDir: File by lazy { File(appContext.filesDir, "attachments").apply { mkdirs() } }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS connections(id TEXT PRIMARY KEY,name TEXT,type TEXT,base_url TEXT,model TEXT,secret TEXT,created_at TEXT,models TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS agents(id TEXT PRIMARY KEY,name TEXT,description TEXT,instructions TEXT,icon TEXT,tools TEXT,custom INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,title TEXT,agent_id TEXT,connection_id TEXT,created_at TEXT,model TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS messages(id TEXT PRIMARY KEY,conversation_id TEXT,role TEXT,content TEXT,created_at TEXT,attachments TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS teams(id TEXT PRIMARY KEY,name TEXT,agent_ids TEXT,folders TEXT,created_at TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS missions(id TEXT PRIMARY KEY,team_id TEXT,title TEXT,status TEXT,result TEXT,created_at TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS mission_events(id TEXT PRIMARY KEY,mission_id TEXT,agent_id TEXT,content TEXT,created_at TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY,value TEXT)")
        createIntegrationTables(db)
        createCodeTables(db)
        seedAgents(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            val teams = db.rawQuery("pragma table_info(teams)", null)
            var hasFolders = false
            while (teams.moveToNext()) if (teams.getString(teams.getColumnIndexOrThrow("name")) == "folders") hasFolders = true
            teams.close()
            if (!hasFolders) db.execSQL("ALTER TABLE teams ADD COLUMN folders TEXT")
        }
        if (oldVersion < 3) createIntegrationTables(db)
        if (oldVersion < 4) {
            val messages = db.rawQuery("pragma table_info(messages)", null)
            var hasAttachments = false
            while (messages.moveToNext()) if (messages.getString(messages.getColumnIndexOrThrow("name")) == "attachments") hasAttachments = true
            messages.close()
            if (!hasAttachments) db.execSQL("ALTER TABLE messages ADD COLUMN attachments TEXT")
        }
        if (oldVersion < 5) {
            // 0.9.16 stored base64 images inside the row, which a cursor cannot
            // read back; payloads now live in files (short "@file:" pointer).
            db.execSQL("UPDATE messages SET attachments=NULL WHERE attachments IS NOT NULL AND length(attachments)>500000")
        }
        if (oldVersion < 6) createCodeTables(db)
        if (oldVersion < 7) {
            // One provider, several models; one conversation, one chosen model.
            if (!hasColumn(db, "connections", "models")) db.execSQL("ALTER TABLE connections ADD COLUMN models TEXT")
            if (!hasColumn(db, "conversations", "model")) db.execSQL("ALTER TABLE conversations ADD COLUMN model TEXT")
        }
        seedAgents(db)
    }

    /** Code-mode projects: a name, an optional SAF folder (read-only) and a conversation. */
    private fun createCodeTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS code_projects(id TEXT PRIMARY KEY,name TEXT,folder_uri TEXT,conversation_id TEXT,created_at TEXT)"
        )
    }

    private fun createIntegrationTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS integrations(id TEXT PRIMARY KEY,name TEXT,kind TEXT,config TEXT,secret TEXT,enabled INTEGER DEFAULT 1,created_at TEXT)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS automations(id TEXT PRIMARY KEY,name TEXT,agent_id TEXT,prompt TEXT,interval_minutes INTEGER,enabled INTEGER DEFAULT 1,last_run TEXT,last_result TEXT,created_at TEXT)"
        )
    }

    private fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean {
        var found = false
        db.rawQuery("pragma table_info($table)", null).use { c ->
            while (c.moveToNext()) {
                if (c.getString(c.getColumnIndexOrThrow("name")) == column) found = true
            }
        }
        return found
    }

    private fun parseModels(raw: String?, fallback: String): List<String> {
        val list = ArrayList<String>()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = org.json.JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i).trim()
                    if (value.isNotEmpty() && value !in list) list.add(value)
                }
            }
        }
        val def = fallback.trim()
        if (def.isNotEmpty()) {
            list.remove(def)
            list.add(0, def)
        }
        return list
    }

    private fun seedAgents(db: SQLiteDatabase) {
        for (a in BUILT_IN_AGENTS) {
            db.execSQL(
                "INSERT OR IGNORE INTO agents(id,name,description,instructions,icon,tools,custom) VALUES(?,?,?,?,?,?,0)",
                arrayOf(a.id, a.name, a.description, a.instructions, a.icon, a.tools.joinToString(",") { "\"$it\"" })
            )
            // Built-in wording is code, not user data: refresh it on upgrade so
            // prompt improvements reach existing installs (custom agents untouched).
            // UPDATE after INSERT works on every supported SQLite (no UPSERT on Android 7).
            db.execSQL(
                "UPDATE agents SET name=?,description=?,instructions=?,icon=?,tools=? WHERE id=? AND custom=0",
                arrayOf(a.name, a.description, a.instructions, a.icon, a.tools.joinToString(",") { "\"$it\"" }, a.id)
            )
        }
    }

    private fun now() = java.time.Instant.now().toString()

    private fun jsonArrayOf(values: List<String>): String {
        val array = org.json.JSONArray()
        values.forEach { array.put(it) }
        return array.toString()
    }

    fun appData(): AppData {
        val db = readableDatabase
        return AppData(
            agents = query(db, "SELECT * FROM agents ORDER BY custom,name") { c ->
                Agent(
                    c.getString(c.getColumnIndexOrThrow("id")),
                    c.getString(c.getColumnIndexOrThrow("name")),
                    c.getString(c.getColumnIndexOrThrow("description")) ?: "",
                    c.getString(c.getColumnIndexOrThrow("instructions")) ?: "",
                    c.getString(c.getColumnIndexOrThrow("icon")) ?: "sparkles",
                    c.getString(c.getColumnIndexOrThrow("tools")) ?: "[]",
                    c.getInt(c.getColumnIndexOrThrow("custom"))
                )
            },
            connections = query(db, "SELECT id,name,type,base_url,model,created_at,models FROM connections ORDER BY created_at") { c ->
                val model = c.getString(4) ?: ""
                Connection(
                    c.getString(0), c.getString(1), c.getString(2),
                    c.getString(3) ?: "", model, c.getString(5) ?: "",
                    parseModels(c.getString(6), model)
                )
            },
            conversations = query(db, "SELECT id,title,agent_id,connection_id,created_at,model FROM conversations ORDER BY created_at DESC") { c ->
                Conversation(c.getString(0), c.getString(1) ?: "", c.getString(2), c.getString(3), c.getString(4) ?: "", c.getString(5) ?: "")
            },
            teams = query(db, "SELECT id,name,agent_ids,folders,created_at FROM teams ORDER BY created_at DESC") { c ->
                Team(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "[]", c.getString(3), c.getString(4) ?: "")
            },
            settings = query(db, "SELECT key,value FROM settings") { c -> c.getString(0) to (c.getString(1) ?: "") }.toMap(),
            integrations = integrations(),
            automations = automations(),
            encryptionAvailable = true
        )
    }

    // ── integrations ────────────────────────────────────────────────────────
    fun integrations(): List<Integration> = query(
        readableDatabase,
        "SELECT id,name,kind,config,enabled,created_at FROM integrations ORDER BY created_at"
    ) { c ->
        Integration(
            c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3) ?: "",
            c.getInt(4) == 1, c.getString(5) ?: ""
        )
    }

    fun saveIntegration(name: String, kind: String, config: String, secret: String, id: String? = null): String {
        val key = id ?: UUID.randomUUID().toString()
        val db = writableDatabase
        val values = ContentValues().apply {
            put("name", name)
            put("kind", kind)
            put("config", config)
            put("enabled", 1)
        }
        val existing = query(db, "SELECT id FROM integrations WHERE id='${key.replace("'", "''")}'") { it.getString(0) }
            .firstOrNull()
        if (existing == null) {
            values.put("id", key)
            values.put("secret", secret)
            values.put("created_at", now())
            db.insertWithOnConflict("integrations", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            if (secret.isNotEmpty()) values.put("secret", secret)
            db.update("integrations", values, "id=?", arrayOf(key))
        }
        return key
    }

    fun integrationSecret(id: String): String? =
        query(readableDatabase, "SELECT secret FROM integrations WHERE id='${id.replace("'", "''")}'") { it.getString(0) }
            .firstOrNull()

    /** Replaces only the sealed secret, e.g. after an OAuth token refresh. */
    fun updateIntegrationSecret(id: String, secret: String) {
        writableDatabase.execSQL(
            "UPDATE integrations SET secret=? WHERE id=?",
            arrayOf(secret, id)
        )
    }

    fun setIntegrationEnabled(id: String, enabled: Boolean) {
        writableDatabase.execSQL(
            "UPDATE integrations SET enabled=? WHERE id=?",
            arrayOf(if (enabled) 1 else 0, id)
        )
    }

    fun deleteIntegration(id: String) {
        writableDatabase.delete("integrations", "id=?", arrayOf(id))
    }

    // ── 24/7 automations ────────────────────────────────────────────────────
    fun automations(): List<Automation> = query(
        readableDatabase,
        "SELECT id,name,agent_id,prompt,interval_minutes,enabled,last_run,last_result FROM automations ORDER BY created_at"
    ) { c ->
        Automation(
            c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3) ?: "",
            c.getInt(4), c.getInt(5) == 1, c.getString(6) ?: "", c.getString(7) ?: ""
        )
    }

    fun saveAutomation(
        name: String,
        agentId: String,
        prompt: String,
        intervalMinutes: Int,
        id: String? = null
    ): String {
        val key = id ?: UUID.randomUUID().toString()
        val db = writableDatabase
        val values = ContentValues().apply {
            put("name", name)
            put("agent_id", agentId)
            put("prompt", prompt)
            put("interval_minutes", intervalMinutes.coerceAtLeast(15))
        }
        val existing = query(db, "SELECT id FROM automations WHERE id='${key.replace("'", "''")}'") { it.getString(0) }
            .firstOrNull()
        if (existing == null) {
            values.put("id", key)
            values.put("enabled", 1)
            values.put("last_run", "")
            values.put("last_result", "")
            values.put("created_at", now())
            db.insertWithOnConflict("automations", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            db.update("automations", values, "id=?", arrayOf(key))
        }
        return key
    }

    fun setAutomationEnabled(id: String, enabled: Boolean) {
        writableDatabase.execSQL(
            "UPDATE automations SET enabled=? WHERE id=?",
            arrayOf(if (enabled) 1 else 0, id)
        )
    }

    fun recordAutomationRun(id: String, result: String) {
        writableDatabase.execSQL(
            "UPDATE automations SET last_run=?,last_result=? WHERE id=?",
            arrayOf(now(), result, id)
        )
    }

    fun deleteAutomation(id: String) {
        writableDatabase.delete("automations", "id=?", arrayOf(id))
    }

    private fun <T> query(db: SQLiteDatabase, sql: String, map: (android.database.Cursor) -> T): List<T> {
        val cursor = db.rawQuery(sql, null)
        val out = ArrayList<T>()
        cursor.use { while (it.moveToNext()) out.add(map(it)) }
        return out
    }

    fun agent(id: String): Agent? = query(readableDatabase, "SELECT * FROM agents WHERE id='${id.replace("'", "''")}'") { c ->
        Agent(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6))
    }.firstOrNull()

    fun setting(key: String): String? =
        query(readableDatabase, "SELECT value FROM settings WHERE key='${key.replace("'", "''")}'") { it.getString(0) }.firstOrNull()

    fun setSetting(key: String, value: String) {
        val db = writableDatabase
        val updated = db.compileStatement("UPDATE settings SET value=? WHERE key=?").let {
            it.bindString(1, value); it.bindString(2, key); it.executeUpdateDelete()
        }
        if (updated == 0) db.execSQL("INSERT INTO settings(key,value) VALUES(?,?)", arrayOf(key, value))
    }

    fun connectionSecret(id: String): String? =
        query(readableDatabase, "SELECT secret FROM connections WHERE id='${id.replace("'", "''")}'") { it.getString(0) }.firstOrNull()

    fun connection(id: String): Connection? =
        query(readableDatabase, "SELECT id,name,type,base_url,model,created_at,models FROM connections WHERE id='${id.replace("'", "''")}'") { c ->
            val model = c.getString(4) ?: ""
            Connection(c.getString(0), c.getString(1), c.getString(2), c.getString(3) ?: "", model, c.getString(5) ?: "", parseModels(c.getString(6), model))
        }.firstOrNull()

    fun firstConnectionId(): String? =
        query(readableDatabase, "SELECT id FROM connections ORDER BY created_at LIMIT 1") { it.getString(0) }.firstOrNull()

    fun saveConnection(
        name: String,
        type: String,
        baseUrl: String,
        model: String,
        secret: String,
        id: String? = null,
        models: List<String> = emptyList()
    ): String {
        val key = id ?: UUID.randomUUID().toString()
        val db = writableDatabase
        val cleanModels = ArrayList<String>()
        val primary = model.trim()
        if (primary.isNotEmpty()) cleanModels.add(primary)
        models.forEach { raw -> val m = raw.trim(); if (m.isNotEmpty() && m !in cleanModels) cleanModels.add(m) }
        val values = ContentValues().apply {
            put("name", name)
            put("type", type)
            put("base_url", baseUrl)
            put("model", primary)
            put("models", jsonArrayOf(cleanModels))
        }
        val existing = query(db, "SELECT secret FROM connections WHERE id='${key.replace("'", "''")}'") { it.getString(0) }
            .firstOrNull()
        when {
            existing == null -> {
                values.put("id", key)
                values.put("secret", secret)
                values.put("created_at", now())
                db.insertWithOnConflict("connections", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            else -> {
                if (secret.isNotEmpty()) values.put("secret", secret)
                db.update("connections", values, "id=?", arrayOf(key))
            }
        }
        return key
    }

    fun deleteConnection(id: String) {
        writableDatabase.delete("connections", "id=?", arrayOf(id))
    }

    fun createConversation(agentId: String, connectionId: String?, title: String, model: String? = null): String {
        val id = UUID.randomUUID().toString()
        writableDatabase.execSQL(
            "INSERT INTO conversations(id,title,agent_id,connection_id,created_at,model) VALUES(?,?,?,?,?,?)",
            arrayOf(id, title, agentId, connectionId, now(), model?.takeIf { it.isNotBlank() })
        )
        return id
    }

    /** Provider and model chosen in the chat composer for this conversation. */
    fun setConversationModel(id: String, connectionId: String?, model: String?) {
        val cleanModel = model?.trim()?.takeIf { it.isNotEmpty() }
        writableDatabase.execSQL(
            "UPDATE conversations SET connection_id=?, model=? WHERE id=?",
            arrayOf(connectionId, cleanModel, id)
        )
    }

    /** Code mode always drives its project conversation with the Developer agent. */
    fun setConversationAgent(id: String, agentId: String) {
        writableDatabase.execSQL("UPDATE conversations SET agent_id=? WHERE id=?", arrayOf(agentId, id))
    }

    fun renameConversation(id: String, title: String) {
        writableDatabase.execSQL("UPDATE conversations SET title=? WHERE id=?", arrayOf(title, id))
    }

    fun deleteConversation(id: String) {
        val db = writableDatabase
        runCatching {
            db.rawQuery("SELECT attachments FROM messages WHERE conversation_id=?", arrayOf(id)).use { c ->
                while (c.moveToNext()) attachmentsFile(c.getString(0))?.delete()
            }
        }
        db.delete("messages", "conversation_id=?", arrayOf(id))
        db.delete("code_projects", "conversation_id=?", arrayOf(id))
        db.delete("conversations", "id=?", arrayOf(id))
    }

    fun messages(conversationId: String): List<ChatMessage> {
        val id = conversationId.replace("'", "''")
        val full = runCatching {
            query(
                readableDatabase,
                "SELECT id,role,content,attachments FROM messages WHERE conversation_id='$id' ORDER BY created_at"
            ) { c ->
                ChatMessage(c.getString(0), c.getString(1), c.getString(2), readAttachments(c.getString(3)))
            }
        }
        if (full.isSuccess) return full.getOrDefault(emptyList())
        // A message written by an older build can hold a payload larger than a
        // cursor row: keep the conversation readable and drop the binary part.
        return runCatching {
            query(
                readableDatabase,
                "SELECT id,role,content FROM messages WHERE conversation_id='$id' ORDER BY created_at"
            ) { c -> ChatMessage(c.getString(0), c.getString(1), c.getString(2)) }
        }.getOrDefault(emptyList())
    }

    fun saveMessage(
        conversationId: String,
        role: String,
        content: String,
        attachments: List<Attachment> = emptyList()
    ) {
        writableDatabase.execSQL(
            "INSERT INTO messages(id,conversation_id,role,content,created_at,attachments) VALUES(?,?,?,?,?,?)",
            arrayOf(UUID.randomUUID().toString(), conversationId, role, content, now(), storeAttachments(attachments))
        )
    }

    /** Writes the payload to its own file and keeps a short pointer in the row. */
    private fun storeAttachments(attachments: List<Attachment>): String? {
        val json = encodeAttachments(attachments) ?: return null
        return runCatching {
            val file = File(attachmentsDir, "${UUID.randomUUID()}.json")
            file.writeText(json)
            "@file:${file.name}"
        }.getOrElse { json }
    }

    private fun attachmentsFile(raw: String?): File? {
        if (raw.isNullOrEmpty() || !raw.startsWith("@file:")) return null
        return File(attachmentsDir, raw.removePrefix("@file:"))
    }

    private fun readAttachments(raw: String?): List<Attachment> {
        if (raw.isNullOrEmpty()) return emptyList()
        val file = attachmentsFile(raw)
        if (file == null) return decodeAttachments(raw)
        return runCatching { decodeAttachments(if (file.exists()) file.readText() else null) }
            .getOrDefault(emptyList())
    }

    fun saveAgent(name: String, description: String, instructions: String, icon: String, id: String? = null): String {
        val key = id ?: UUID.randomUUID().toString()
        val db = writableDatabase
        val existing = query(db, "SELECT id FROM agents WHERE id='${key.replace("'", "''")}' AND custom=1") { it.getString(0) }
            .firstOrNull()
        val values = ContentValues().apply {
            put("name", name)
            put("description", description)
            put("instructions", instructions)
            put("icon", icon)
            put("tools", "[]")
            put("custom", 1)
        }
        if (existing == null) {
            values.put("id", key)
            db.insertWithOnConflict("agents", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            db.update("agents", values, "id=?", arrayOf(key))
        }
        return key
    }

    fun deleteCustomAgent(id: String) {
        writableDatabase.delete("agents", "id=? AND custom=1", arrayOf(id))
    }

    fun saveTeam(name: String, agentIds: List<String>, folders: List<String>, id: String? = null): String {
        val key = id ?: UUID.randomUUID().toString()
        val ids = jsonArrayOf(agentIds)
        val dirs = jsonArrayOf(folders)
        val db = writableDatabase
        val existing = query(db, "SELECT id FROM teams WHERE id='${key.replace("'", "''")}'") { it.getString(0) }.firstOrNull()
        val values = ContentValues().apply {
            put("name", name)
            put("agent_ids", ids)
            put("folders", dirs)
        }
        if (existing == null) {
            values.put("id", key)
            values.put("created_at", now())
            db.insertWithOnConflict("teams", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            db.update("teams", values, "id=?", arrayOf(key))
        }
        return key
    }

    fun deleteTeam(id: String) {
        val db = writableDatabase
        db.execSQL("DELETE FROM mission_events WHERE mission_id IN (SELECT id FROM missions WHERE team_id=?)", arrayOf(id))
        db.delete("missions", "team_id=?", arrayOf(id))
        db.delete("teams", "id=?", arrayOf(id))
    }

    fun team(id: String): Team? =
        query(readableDatabase, "SELECT id,name,agent_ids,folders,created_at FROM teams WHERE id='${id.replace("'", "''")}'") { c ->
            Team(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "[]", c.getString(3), c.getString(4) ?: "")
        }.firstOrNull()

    fun startMission(teamId: String, title: String): String {
        val id = UUID.randomUUID().toString()
        writableDatabase.execSQL(
            "INSERT INTO missions(id,team_id,title,status,result,created_at) VALUES(?,?,?,?,?,?)",
            arrayOf(id, teamId, title, "running", "", now())
        )
        return id
    }

    fun recordEvent(missionId: String, agentId: String, content: String) {
        writableDatabase.insertWithOnConflict(
            "mission_events", null,
            ContentValues().apply {
                put("id", UUID.randomUUID().toString())
                put("mission_id", missionId)
                put("agent_id", agentId)
                put("content", content)
                put("created_at", now())
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun finishMission(id: String, status: String, result: String) {
        writableDatabase.execSQL(
            "UPDATE missions SET status=?,result=? WHERE id=?",
            arrayOf(status, result, id)
        )
    }

    fun missionEvents(missionId: String): List<MissionEvent> =
        query(readableDatabase, "SELECT mission_id,agent_id,content FROM mission_events WHERE mission_id='${missionId.replace("'", "''")}' ORDER BY created_at") { c ->
            MissionEvent(c.getString(0), c.getString(1), c.getString(2))
        }

    // ── code mode ───────────────────────────────────────────────────────────
    private fun mapCodeProject(c: android.database.Cursor) = CodeProject(
        c.getString(0) ?: "",
        c.getString(1) ?: "",
        c.getString(2) ?: "",
        c.getString(3) ?: "",
        c.getString(4) ?: ""
    )

    fun codeProjects(): List<CodeProject> = query(
        readableDatabase,
        "SELECT id,name,folder_uri,conversation_id,created_at FROM code_projects ORDER BY created_at DESC"
    ) { c -> mapCodeProject(c) }

    fun codeProjectForConversation(conversationId: String): CodeProject? = query(
        readableDatabase,
        "SELECT id,name,folder_uri,conversation_id,created_at FROM code_projects WHERE conversation_id='${conversationId.replace("'", "''")}' LIMIT 1"
    ) { c -> mapCodeProject(c) }.firstOrNull()

    fun createCodeProject(name: String, folderUri: String, conversationId: String): String {
        val id = UUID.randomUUID().toString()
        writableDatabase.insertWithOnConflict(
            "code_projects", null,
            ContentValues().apply {
                put("id", id)
                put("name", name)
                put("folder_uri", folderUri)
                put("conversation_id", conversationId)
                put("created_at", now())
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
        return id
    }

    fun deleteCodeProject(id: String) {
        writableDatabase.delete("code_projects", "id=?", arrayOf(id))
    }

    fun deleteCodeProjectForConversation(conversationId: String) {
        writableDatabase.delete("code_projects", "conversation_id=?", arrayOf(conversationId))
    }
}
