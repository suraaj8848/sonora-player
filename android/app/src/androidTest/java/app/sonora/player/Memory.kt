package app.sonora.player

import androidx.test.platform.app.InstrumentationRegistry

/** A database in memory with Android's own SQLite, for the shared tests. */
fun memorySql() = openSql(InstrumentationRegistry.getInstrumentation().targetContext, null)
