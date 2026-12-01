package com.example.util

/** Lets the UI turn a photo key (what the web app and synced records store) into its image data. */
object PhotoResolver {
  @Volatile var lookup: (suspend (String) -> String?)? = null

  fun isDirectModel(raw: String): Boolean {
    val t = raw.trim()
    return t.startsWith("data:", true) || t.startsWith("content:", true) || t.startsWith("file:", true) ||
      t.startsWith("http", true) || t.startsWith("/")
  }
}
