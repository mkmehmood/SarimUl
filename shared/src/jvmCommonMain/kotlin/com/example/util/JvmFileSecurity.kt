package com.example.util

import java.io.File
import com.example.util.security.SafeFileNames

/** JVM-only file-system extension for [SafeFileNames.resolveInsideDir]. */
fun SafeFileNames.resolveInsideDir(directory: File, rawFileName: String): File {
  val isSafe = rawFileName.isNotBlank() &&
    rawFileName != "." &&
    rawFileName != ".." &&
    !rawFileName.contains('/') &&
    !rawFileName.contains('\\') &&
    !rawFileName.contains('\u0000') &&
    !rawFileName.contains("..")
  require(isSafe) { "Invalid file name: $rawFileName" }
  val base = directory.canonicalFile
  val candidate = File(base, rawFileName).canonicalFile
  val basePath = base.path.trimEnd(File.separatorChar) + File.separatorChar
  require(candidate.path.startsWith(basePath)) { "Path escapes target directory: $rawFileName" }
  return candidate
}

/**
 * Restricts directories (`0700`) and files (`0600`) to owner-only access on POSIX and JVM systems,
 * preventing other local users or unprivileged readers from accessing cached databases or sessions.
 */
object OwnerFilePermissions {
  fun restrictDir(dir: File?) {
    if (dir == null) return
    runCatching {
      dir.mkdirs()
      dir.setReadable(false, false)
      dir.setWritable(false, false)
      dir.setExecutable(false, false)
      dir.setReadable(true, true)
      dir.setWritable(true, true)
      dir.setExecutable(true, true)
      applyPosixMode(dir, "rwx------")
    }
  }

  fun restrictFile(file: File?) {
    if (file == null || !file.exists()) return
    runCatching {
      file.setExecutable(false, false)
      file.setReadable(false, false)
      file.setWritable(false, false)
      file.setReadable(true, true)
      file.setWritable(true, true)
      applyPosixMode(file, "rw-------")
    }
  }

  private fun applyPosixMode(target: File, perms: String) {
    runCatching {
      val filesCls = Class.forName("java.nio.file.Files")
      val pathCls = Class.forName("java.nio.file.Path")
      val posixCls = Class.forName("java.nio.file.attribute.PosixFilePermissions")
      val path = File::class.java.getMethod("toPath").invoke(target)
      val permSet = posixCls.getMethod("fromString", String::class.java).invoke(null, perms)
      filesCls.getMethod("setPosixFilePermissions", pathCls, Set::class.java).invoke(null, path, permSet)
    }
  }
}
