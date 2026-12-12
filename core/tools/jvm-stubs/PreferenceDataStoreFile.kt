package androidx.datastore.preferences

import android.content.Context
import java.io.File

/** JVM 替身：真机上返回 filesDir/datastore/<name>.preferences_pb。 */
fun Context.preferencesDataStoreFile(name: String): File = error("DataStore files unavailable in JVM tests: $name")
