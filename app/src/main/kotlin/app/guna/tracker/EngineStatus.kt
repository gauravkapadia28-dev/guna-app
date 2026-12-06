package app.guna.tracker

/** Turns the engine's `ping()` fields into the line the debug screen shows. */
fun describeEngine(engine: String?, ok: Boolean): String =
    if (engine == null) "Engine did not answer" else "Engine version: $engine (ok=$ok)"
