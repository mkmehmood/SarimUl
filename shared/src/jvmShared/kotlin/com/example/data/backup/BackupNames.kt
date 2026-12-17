package com.example.data.backup

/** Platform-free backup file naming rules for encrypted `.gznd` backups. */
object BackupNames {
  const val EXTENSION = "gznd"
  const val MIME = "application/x-gznd-backup"

  private val BACKUP_NAME = Regex("\\.(gznd|gnzd)(\\.(bin|dat|txt))?$")

  fun hasBackupExtension(name: String?): Boolean {
    val n = name?.trim()?.lowercase().orEmpty()
    return BACKUP_NAME.containsMatchIn(n)
  }

  fun isExactBackupName(name: String?): Boolean = name?.trim()?.lowercase()?.endsWith(".gznd") == true
}
