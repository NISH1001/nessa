package dev.nish.nessa.history

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.historyMetaStore by preferencesDataStore(name = "nessa_history_meta")

class DataStoreSyncProgress(context: Context) : SyncProgress {
    private val store = context.applicationContext.historyMetaStore
    override suspend fun backfillDone() = store.data.first()[DONE] == true
    override suspend fun markBackfillDone() { store.edit { it[DONE] = true } }
    override fun whiskerWeight(): Flow<Double?> = store.data.map { it[WEIGHT] }.distinctUntilChanged()
    override suspend fun setWhiskerWeight(lb: Double) { store.edit { it[WEIGHT] = lb } }
    private companion object {
        val DONE = booleanPreferencesKey("backfill_done")
        val WEIGHT = doublePreferencesKey("whisker_weight_lb")
    }
}
