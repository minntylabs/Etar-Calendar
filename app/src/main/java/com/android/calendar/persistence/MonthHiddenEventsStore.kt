/*
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.android.calendar.persistence

import android.content.Context
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener

/**
 * Remembers, on this device only, which events the user has hidden from the month view.
 * Other views and reminders are unaffected.
 */
class MonthHiddenEventsStore(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    /** Whether the month view should temporarily ignore the hidden state and show everything. */
    var showHidden: Boolean
        get() = prefs.getBoolean(KEY_SHOW_HIDDEN, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_HIDDEN, value).apply()

    fun getHiddenKeys(): List<EventSeriesKey> =
        prefs.getStringSet(KEY_HIDDEN_EVENTS, null).orEmpty()
            .mapNotNull(EventSeriesKey::deserialize)

    fun isHidden(key: EventSeriesKey): Boolean = getHiddenKeys().any { it.matches(key) }

    fun setHidden(key: EventSeriesKey, hidden: Boolean) {
        val others = getHiddenKeys().filterNot { it.matches(key) }
        save(if (hidden) others + key else others)
    }

    /**
     * Adds the server id to entries that were hidden before their event had synced, so they can
     * still be recognised if row ids later change.
     */
    fun linkSyncIds(loadedKeys: Collection<EventSeriesKey>) {
        val hidden = getHiddenKeys()
        if (hidden.none { it.syncId == null }) return
        val synced = loadedKeys.filter { it.syncId != null }.associateBy { it.rowId }
        val linked = hidden.map { if (it.syncId == null) synced[it.rowId] ?: it else it }
        if (linked != hidden) save(linked)
    }

    /** The caller must keep a reference to [listener]; preferences only hold it weakly. */
    fun registerListener(listener: OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun unregisterListener(listener: OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    private fun save(keys: List<EventSeriesKey>) =
        prefs.edit().putStringSet(KEY_HIDDEN_EVENTS, keys.map { it.serialize() }.toSet()).apply()

    private companion object {
        const val PREFS_NAME = "month_hidden_events"
        const val KEY_HIDDEN_EVENTS = "hidden_events"
        const val KEY_SHOW_HIDDEN = "show_hidden"
    }
}
