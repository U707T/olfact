package androidx.datastore.preferences.core

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.File

/** JVM 替身：真机上由 androidx.datastore 提供 create(corruptionHandler, migrations, scope, produceFile)。 */
object PreferenceDataStoreFactory {
    fun create(
        corruptionHandler: ReplaceFileCorruptionHandler<Preferences>? = null,
        produceFile: () -> File,
    ): DataStore<Preferences> = error("Android DataStore factory unavailable: use the injected fake")
}
