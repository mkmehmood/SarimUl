package com.example.data.remote

import com.google.firebase.auth.FirebaseUser

/** Firebase-backed [SyncUser]; [raw] gives Android code the underlying FirebaseUser. */
class FirebaseSyncUser(val raw: FirebaseUser) : SyncUser {
  override val uid: String get() = raw.uid
  override val displayName: String? get() = raw.displayName
  override val email: String? get() = raw.email
}
