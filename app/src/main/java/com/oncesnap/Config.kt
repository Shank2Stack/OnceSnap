package com.oncesnap

import android.content.Context

object Config {
    const val DEFAULT_FIREBASE_DB_URL = "https://ohsnap-a06f8-default-rtdb.firebaseio.com"

    private const val PREFS_NAME = "oncesnap_prefs"
    private const val KEY_DB_URL = "firebase_db_url"

    fun getDatabaseUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_DB_URL, "")?.trim().orEmpty()
        val url = if (saved.isNotEmpty()) saved else DEFAULT_FIREBASE_DB_URL.trim()
        return url.trimEnd('/')
    }

    fun saveDatabaseUrl(context: Context, url: String) {
        val cleaned = url.trim().trimEnd('/')
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DB_URL, cleaned)
            .apply()
    }
}
