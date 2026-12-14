package com.android.calendar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.android.calendar.persistence.EventSeriesKey;
import com.android.calendar.persistence.MonthHiddenEventsStore;

import org.junit.Test;

import java.util.Collections;

public class MonthHiddenEventsStoreTest {
    private final MonthHiddenEventsStore mStore =
            new MonthHiddenEventsStore(new FakeSharedPreferences());

    @Test
    public void hidingCanBeUndone() {
        EventSeriesKey key = EventSeriesKey.of(5, "abc", 0, null);
        mStore.setHidden(key, true);
        assertTrue(mStore.isHidden(key));
        assertFalse(mStore.isHidden(EventSeriesKey.of(6, "def", 0, null)));
        mStore.setHidden(key, false);
        assertFalse(mStore.isHidden(key));
    }

    @Test
    public void editedOccurrenceSharesTheStateOfItsSeries() {
        mStore.setHidden(EventSeriesKey.of(5, "abc", 0, null), true);
        assertTrue(mStore.isHidden(EventSeriesKey.of(9, "abc_2026", 5, "abc")));
        assertTrue(mStore.isHidden(EventSeriesKey.of(9, null, 5, null)));
    }

    @Test
    public void unsyncedEventStaysHiddenAfterSyncAndRowIdChange() {
        mStore.setHidden(EventSeriesKey.of(5, null, 0, null), true);
        EventSeriesKey synced = EventSeriesKey.of(5, "abc", 0, null);
        assertTrue(mStore.isHidden(synced));
        mStore.linkSyncIds(Collections.singletonList(synced));
        assertEquals(Collections.singletonList(synced), mStore.getHiddenKeys());
        assertTrue(mStore.isHidden(EventSeriesKey.of(70, "abc", 0, null)));
        assertFalse(mStore.isHidden(EventSeriesKey.of(5, "other", 0, null)));
    }
}
