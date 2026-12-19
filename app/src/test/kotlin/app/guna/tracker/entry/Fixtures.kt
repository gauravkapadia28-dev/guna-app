package app.guna.tracker.entry

import java.io.File

/** Canned bridge answers for tests; every value is synthetic. */
object Fixtures {
    fun ok(result: String) = """{"v":1,"id":"1","ok":true,"result":$result}"""

    fun error(code: String, message: String, field: String? = null): String {
        val detail = field?.let { """{"field":"$it"}""" } ?: "null"
        return """{"v":1,"id":"1","ok":false,"error":{"code":"$code","message":"$message","detail":$detail}}"""
    }

    /** `kinds.list` answered with the real catalogue; unit tests run from the app folder. */
    val kinds: String = ok(File("../data/kinds/entry_kinds.json").readText())

    fun entry(
        id: String = "a1",
        version: Int = 1,
        kind: String = "note",
        payload: String = """{"text":"Example"}""",
        start: String = "2026-01-02T08:10:00.000000Z",
        end: String = start,
        retracted: Boolean = false,
        source: String = "manual",
        confirmed: Boolean = true,
        draftIncomplete: Boolean = false,
        sourceOrigin: String? = null,
    ): String {
        val origin = sourceOrigin?.let { "\"$it\"" } ?: "null"
        return """{"entry_id":"$id","version":$version,"kind":"$kind","payload":$payload,""" +
            """"occurred":{"start":"$start","end":"$end","precision":"exact","tz":"UTC"},""" +
            """"logged_at":"2026-01-02T09:00:00.000000Z","retracted":$retracted,""" +
            """"source":"$source","confirmed":$confirmed,"draft_incomplete":$draftIncomplete,""" +
            """"source_origin":$origin}"""
    }

    fun entries(key: String, vararg entries: String) = ok("""{"$key":[${entries.joinToString(",")}]}""")
}
