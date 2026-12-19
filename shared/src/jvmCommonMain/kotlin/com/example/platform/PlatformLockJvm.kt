package com.example.platform

actual class SarimLock actual constructor()

actual fun <T> sarimSynchronized(lock: SarimLock, block: () -> T): T = synchronized(lock, block)
