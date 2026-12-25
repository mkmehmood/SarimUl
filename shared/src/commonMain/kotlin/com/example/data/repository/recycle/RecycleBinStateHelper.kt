package com.example.data.repository.recycle

import com.example.platform.epochMillis

import com.example.data.local.*
import com.example.data.model.SarimUuid
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.local.codec.*
/**
 * Keeps the Recycle Bin (`deletions` tombstones + `hard_deleted_ids` permanent-purge guards) in sync
 * whenever records or photos are deleted, restored, added, or overwritten in the database.
 */
object RecycleBinStateHelper {
  const val HARD_DELETED_IDS_KEY = "hard_deleted_ids"

  suspend fun removeTombstoneAndEnqueueCloudDelete(
    dao: SarimDao,
    docId: String,
    now: Long = epochMillis(),
    enqueueCloudDelete: Boolean = true,
  ) {
    if (docId.isBlank()) return
    dao.deleteDeletion(docId)
    if (!enqueueCloudDelete) return
    dao.removeOutboxForDoc(SarimFirestoreSchema.COL_DELETIONS, docId)
    dao.insertOutbox(
      NdappOutboxEntity(
        id = SarimUuid.generateUUID(SarimUuid.PREFIX_OB, tsMs = now),
        action = "delete",
        collection = SarimFirestoreSchema.COL_DELETIONS,
        docId = docId,
        payload = null,
        createdAt = now,
      )
    )
  }

  suspend fun clearHardDeletedGuards(
    dao: SarimDao,
    safeReader: SafeSqliteCacheReader,
    pairs: Collection<Pair<String, String>>,
    now: Long = epochMillis(),
  ): Set<String> {
    val cleanPairs = pairs.filter { it.first.isNotBlank() && it.second.isNotBlank() }.distinct()
    if (cleanPairs.isEmpty()) return emptySet()
    val kv = safeReader.getKvByUserKeyOnce(HARD_DELETED_IDS_KEY) ?: return emptySet()
    val raw = kv.value?.takeIf { it.isNotBlank() } ?: return emptySet()
    val map = JsonCodecs.decodeObjectPreservingNulls(raw).toMutableMap()
    val removedDocIds = linkedSetOf<String>()
    cleanPairs.forEach { (col, docId) ->
      if (map.remove("$col:$docId") != null) {
        removedDocIds += docId
      }
    }
    if (removedDocIds.isEmpty()) return emptySet()
    if (map.isEmpty()) {
      dao.deleteKv(HARD_DELETED_IDS_KEY)
    } else {
      dao.upsertKv(kv.copy(value = JsonCodecs.encodeMap(map), ts = now))
    }
    return removedDocIds
  }

  /**
   * Clears any stale Recycle Bin tombstone (`deletions`) or permanent-delete guard (`hard_deleted_ids`)
   * when an entity or photo is added, edited, synced back to active, or restored.
   */
  suspend fun clearRecycleStateForUpsert(
    dao: SarimDao,
    safeReader: SafeSqliteCacheReader,
    collectionAndDocIds: Collection<Pair<String, String>>,
    enqueueCloudDeletionDelete: Boolean = true,
    forceCloudDeletionDelete: Boolean = false,
    now: Long = epochMillis(),
  ) {
    val cleanPairs = collectionAndDocIds.filter { it.first.isNotBlank() && it.second.isNotBlank() }.distinct()
    if (cleanPairs.isEmpty()) return
    val targetDocIds = cleanPairs.mapTo(hashSetOf()) { it.second }
    val matchingTombstones = dao.getAllDeletions().filter { t ->
      t.id in targetDocIds || (t.recordId.isNotBlank() && t.recordId in targetDocIds)
    }
    val clearedTombstoneIds = linkedSetOf<String>()
    matchingTombstones.forEach { t ->
      dao.deleteDeletion(t.id)
      clearedTombstoneIds += t.id
      if (t.recordId.isNotBlank() && t.recordId != t.id) {
        dao.deleteDeletion(t.recordId)
        clearedTombstoneIds += t.recordId
      }
    }
    val removedGuardDocIds = clearHardDeletedGuards(dao, safeReader, cleanPairs, now)
    val pendingSetTombstoneDocIds = safeReader.getOutboxAllOnce()
      .asSequence()
      .filter { it.collection == SarimFirestoreSchema.COL_DELETIONS && it.action == "set" && it.docId in targetDocIds }
      .mapTo(linkedSetOf()) { it.docId }

    val cloudClearIds = if (!enqueueCloudDeletionDelete) {
      emptySet()
    } else if (forceCloudDeletionDelete) {
      clearedTombstoneIds + removedGuardDocIds + pendingSetTombstoneDocIds + targetDocIds
    } else {
      clearedTombstoneIds + removedGuardDocIds + pendingSetTombstoneDocIds
    }

    cloudClearIds.forEach { docId ->
      if (docId.isNotBlank()) {
        dao.removeOutboxForDoc(SarimFirestoreSchema.COL_DELETIONS, docId)
        dao.insertOutbox(
          NdappOutboxEntity(
            id = SarimUuid.generateUUID(SarimUuid.PREFIX_OB, tsMs = now),
            action = "delete",
            collection = SarimFirestoreSchema.COL_DELETIONS,
            docId = docId,
            payload = null,
            createdAt = now,
          )
        )
      }
    }
  }
}
