package com.example.platform

import platform.Foundation.NSRecursiveLock

actual class SarimLock actual constructor() {
  internal val delegate = NSRecursiveLock()
}

actual fun <T> sarimSynchronized(lock: SarimLock, block: () -> T): T {
  lock.delegate.lock()
  try {
    return block()
  } finally {
    lock.delegate.unlock()
  }
}
