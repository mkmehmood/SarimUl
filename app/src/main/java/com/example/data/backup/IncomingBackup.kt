package com.example.data.backup

/** An encrypted backup file handed to the app from outside (file manager, share sheet, "Open with"). */
class IncomingBackup(val name: String, val bytes: ByteArray)
