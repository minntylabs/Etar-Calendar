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

/**
 * Identifies an event for local, per-event preferences. For a repeating event, every occurrence
 * shares one key, including occurrences that were edited individually.
 *
 * @property rowId Local database id of the event, or of its series.
 * @property syncId Server id of the event, or of its series; null until it has been synced.
 */
data class EventSeriesKey(val rowId: Long, val syncId: String?) {

    /**
     * Server ids are preferred, because row ids are reassigned if calendar storage is rebuilt.
     */
    fun matches(other: EventSeriesKey): Boolean =
        if (syncId != null && other.syncId != null) syncId == other.syncId
        else rowId == other.rowId

    fun serialize(): String = "$rowId$SEPARATOR${syncId.orEmpty()}"

    companion object {
        private const val SEPARATOR = '|'

        /** Builds the key from an event's own ids and, for an exception, those of its series. */
        @JvmStatic
        fun of(id: Long, syncId: String?, originalId: Long, originalSyncId: String?) =
            if (originalId > 0 || !originalSyncId.isNullOrEmpty()) {
                EventSeriesKey(if (originalId > 0) originalId else id,
                    originalSyncId?.ifEmpty { null })
            } else {
                EventSeriesKey(id, syncId?.ifEmpty { null })
            }

        fun deserialize(value: String): EventSeriesKey? {
            val rowId = value.substringBefore(SEPARATOR).toLongOrNull() ?: return null
            return EventSeriesKey(rowId, value.substringAfter(SEPARATOR, "").ifEmpty { null })
        }
    }
}
