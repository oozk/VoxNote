@file:Suppress("PackageDirectoryMismatch")
package androidx.room

/** Room has this on Android only. Calls within a transaction join it. */
suspend fun <R> RoomDatabase.withTransaction(block: suspend () -> R): R = useWriterConnection { it.immediateTransaction { block() } }
