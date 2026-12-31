package pl.family.airchat.core

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Baza wiadomości. Każdy autor numeruje swoje wiadomości od 1 bez przerw,
 * więc do synchronizacji wystarcza ostatni numer każdego autora.
 */
class Store(context: Context, private val me: String, name: String = "chat.db") :
    SQLiteOpenHelper(context, name, null, 2) {

    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE member(id TEXT PRIMARY KEY, name TEXT NOT NULL, pub BLOB NOT NULL, nameTs INTEGER NOT NULL," +
                "address TEXT NOT NULL, addressTs INTEGER NOT NULL, hidden INTEGER NOT NULL DEFAULT 0)"
        )
        // conv = NULL oznacza cudzą rozmowę prywatną, którą tylko przekazujemy; plain = odszyfrowana treść.
        db.execSQL(
            "CREATE TABLE msg(author TEXT NOT NULL, seq INTEGER NOT NULL, recipient TEXT NOT NULL, sortTs INTEGER NOT NULL," +
                "wallTs INTEGER NOT NULL, blobId TEXT NOT NULL, blobSize INTEGER NOT NULL, body BLOB NOT NULL," +
                "conv TEXT, plain BLOB, unread INTEGER NOT NULL, PRIMARY KEY(author, seq))"
        )
        db.execSQL("CREATE INDEX msg_conv ON msg(conv, sortTs)")
        db.execSQL(
            "CREATE TABLE have(device TEXT NOT NULL, author TEXT NOT NULL, seq INTEGER NOT NULL, PRIMARY KEY(device, author))"
        )
        createStatus(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createStatus(db)
    }

    private fun createStatus(db: SQLiteDatabase) = db.execSQL(
        "CREATE TABLE status(id TEXT PRIMARY KEY, seen INTEGER NOT NULL, locTs INTEGER NOT NULL, lat REAL, lon REAL, accuracy REAL NOT NULL)"
    )

    // --- Członkowie ---

    fun members(includeHidden: Boolean = true): List<Member> {
        val filter = if (includeHidden) "" else " WHERE hidden = 0"
        return select("SELECT id, name, pub, nameTs, address, addressTs FROM member$filter ORDER BY name COLLATE NOCASE") {
            Member(it.getString(0), it.getString(1), it.getBlob(2), it.getLong(3), it.getString(4), it.getLong(5))
        }
    }

    fun member(id: String): Member? = members().firstOrNull { it.id == id }

    /** Scala rekord z nowszymi danymi. Zwraca wynik, jeśli coś się zmieniło. */
    fun mergeMember(m: Member): Member? {
        val old = member(m.id)
        val merged = if (old == null) m else old.copy(
            name = if (m.nameTs > old.nameTs) m.name else old.name,
            nameTs = maxOf(m.nameTs, old.nameTs),
            address = if (m.addressTs > old.addressTs) m.address else old.address,
            addressTs = maxOf(m.addressTs, old.addressTs),
        )
        if (merged == old) return null
        val values = ContentValues().apply {
            put("name", merged.name); put("pub", merged.publicKey); put("nameTs", merged.nameTs)
            put("address", merged.address); put("addressTs", merged.addressTs)
        }
        if (old == null) {
            values.put("id", merged.id)
            writableDatabase.insertOrThrow("member", null, values)
        } else {
            writableDatabase.update("member", values, "id = ?", arrayOf(merged.id))
        }
        return merged
    }

    fun setHidden(id: String, hidden: Boolean) {
        writableDatabase.execSQL("UPDATE member SET hidden = ? WHERE id = ?", arrayOf<Any>(if (hidden) 1 else 0, id))
    }

    // --- Ostatnia dostępność i położenie ---

    fun statuses(): List<Status> = select("SELECT id, seen, locTs, lat, lon, accuracy FROM status") {
        // SQLite zapisuje NaN jako NULL.
        fun degrees(column: Int) = if (it.isNull(column)) Double.NaN else it.getDouble(column)
        Status(it.getString(0), it.getLong(1), it.getLong(2), degrees(3), degrees(4), it.getFloat(5))
    }

    fun status(id: String): Status? = statuses().firstOrNull { it.id == id }

    /**
     * Zostawia nowszy czas dostępności i nowsze położenie. Zwraca wynik, jeśli coś się zmieniło.
     * Czas późniejszy o mniej niż [seenStep] jest pomijany.
     */
    fun mergeStatus(s: Status, seenStep: Long = 0): Status? {
        val old = status(s.id) ?: Status(s.id)
        val merged = (if (s.locTs > old.locTs) s else old).copy(seen = if (s.seen > old.seen + seenStep) s.seen else old.seen)
        if (merged == old) return null
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO status VALUES(?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(merged.id, merged.seen, merged.locTs, merged.lat.takeIf { merged.hasLocation }, merged.lon.takeIf { merged.hasLocation }, merged.accuracy),
        )
        return merged
    }

    // --- Wiadomości ---

    fun maxSeq(author: String): Long = number("SELECT IFNULL(MAX(seq), 0) FROM msg WHERE author = ?", author)
    fun maxSortTs(): Long = number("SELECT IFNULL(MAX(sortTs), 0) FROM msg")
    fun authors(): List<String> = select("SELECT DISTINCT author FROM msg") { it.getString(0) }

    fun insert(e: Envelope, plain: ByteArray?) {
        val conv = when {
            e.to == GROUP -> GROUP
            e.author == me -> e.to
            e.to == me -> e.author
            else -> null
        }
        writableDatabase.insertOrThrow("msg", null, ContentValues().apply {
            put("author", e.author); put("seq", e.seq); put("recipient", e.to); put("sortTs", e.sortTs)
            put("wallTs", e.wallTs); put("blobId", e.blobId); put("blobSize", e.blobSize); put("body", e.body)
            put("conv", conv); put("plain", plain); put("unread", if (conv != null && e.author != me) 1 else 0)
        })
    }

    fun range(author: String, after: Long, limit: Int = 100): List<Envelope> =
        select("SELECT $ENV FROM msg WHERE author = ? AND seq > ? ORDER BY seq LIMIT $limit", author, after.toString(), map = ::envelope)

    /** Wiadomości do mnie, których nie dało się odszyfrować, bo autor nie był jeszcze znany. */
    fun undecoded(author: String): List<Envelope> =
        select("SELECT $ENV FROM msg WHERE author = ? AND conv IS NOT NULL AND plain IS NULL", author, map = ::envelope)

    fun setPlain(author: String, seq: Long, plain: ByteArray) {
        writableDatabase.execSQL("UPDATE msg SET plain = ? WHERE author = ? AND seq = ?", arrayOf<Any>(plain, author, seq))
    }

    /** Najnowsze pierwsze. */
    fun conversation(conv: String, limit: Int): List<ChatMessage> = select(
        "SELECT $CHAT FROM msg WHERE conv = ? AND plain IS NOT NULL ORDER BY sortTs DESC, author DESC, seq DESC LIMIT $limit",
        conv, map = ::chatMessage,
    )

    fun message(author: String, seq: Long): ChatMessage? = select(
        "SELECT $CHAT FROM msg WHERE author = ? AND seq = ? AND plain IS NOT NULL", author, seq.toString(), map = ::chatMessage,
    ).firstOrNull()

    fun unreadCounts():Map<String, Int> = select(
        "SELECT conv, COUNT(*) FROM msg WHERE unread = 1 AND plain IS NOT NULL GROUP BY conv"
    ) { it.getString(0) to it.getInt(1) }.toMap()

    fun unreadMessages(conv: String): List<ChatMessage> = select(
        "SELECT $CHAT FROM msg WHERE conv = ? AND unread = 1 AND plain IS NOT NULL ORDER BY sortTs DESC LIMIT 8",
        conv, map = ::chatMessage,
    ).reversed()

    fun markRead(conv: String): Boolean = writableDatabase.update(
        "msg", ContentValues().apply { put("unread", 0) }, "conv = ? AND unread = 1", arrayOf(conv)
    ) > 0

    /** Zdjęcia z moich rozmów (identyfikator i rozmiar). */
    fun photoBlobs(): List<Pair<String, Int>> = select(
        "SELECT blobId, blobSize FROM msg WHERE conv IS NOT NULL AND blobId <> '' ORDER BY sortTs DESC"
    ) { it.getString(0) to it.getInt(1) }

    // --- Potwierdzenia ---

    fun haves(): List<Have> =
        select("SELECT device, author, seq FROM have") { Have(it.getString(0), it.getString(1), it.getLong(2)) }

    /** Zwraca tylko te potwierdzenia, które wniosły coś nowego. */
    fun mergeHaves(list: List<Have>): List<Have> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val fresh = list.filter { h ->
                val old = number("SELECT IFNULL(MAX(seq), 0) FROM have WHERE device = ? AND author = ?", h.device, h.author)
                (h.seq > old).also {
                    if (it) db.execSQL("INSERT OR REPLACE INTO have VALUES(?, ?, ?)", arrayOf<Any>(h.device, h.author, h.seq))
                }
            }
            db.setTransactionSuccessful()
            return fresh
        } finally {
            db.endTransaction()
        }
    }

    private fun envelope(c: Cursor) = Envelope(
        c.getString(0), c.getLong(1), c.getString(2), c.getLong(3), c.getLong(4), c.getString(5), c.getInt(6), c.getBlob(7)
    )

    private fun chatMessage(c: Cursor) = ChatMessage(
        c.getString(0), c.getLong(1), c.getString(2), c.getLong(3), c.getString(4), Body.decode(c.getBlob(5))
    )

    private fun number(query: String, vararg args: String): Long = select(query, *args) { it.getLong(0) }.first()

    // writableDatabase, bo w trakcie transakcji odczyt musi widzieć jej zmiany.
    private fun <T> select(query: String, vararg args: String, map: (Cursor) -> T): List<T> =
        writableDatabase.rawQuery(query, args).use { c -> buildList { while (c.moveToNext()) add(map(c)) } }

    private companion object {
        const val ENV = "author, seq, recipient, sortTs, wallTs, blobId, blobSize, body"
        const val CHAT = "author, seq, recipient, wallTs, blobId, plain"
    }
}
