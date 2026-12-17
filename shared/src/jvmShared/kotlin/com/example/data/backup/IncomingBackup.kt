package com.example.data.backup

/**
 * An encrypted backup file handed to the app from outside (file manager, share sheet, "Open with").
 * [error] is set when the file could not be read, so the person is told instead of nothing happening.
 */
class IncomingBackup(val name: String, val bytes: ByteArray, val error: String? = null)
