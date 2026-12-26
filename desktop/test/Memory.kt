package app.sonora.player

/** A database in memory with the PC's SQLite, for the shared tests. */
fun memorySql(): Sql = JdbcSql(null)
