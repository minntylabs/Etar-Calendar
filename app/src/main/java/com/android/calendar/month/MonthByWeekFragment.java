/*
 * Copyright (C) 2010 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.calendar.month;

import android.app.Activity;
import android.content.ContentUris;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.provider.CalendarContract.Attendees;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Instances;
import android.text.format.DateUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.View.OnTouchListener;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AbsListView.OnScrollListener;

import androidx.annotation.NonNull;
import androidx.fragment.app.FragmentManager;
import androidx.loader.app.LoaderManager;
import androidx.loader.content.CursorLoader;
import androidx.loader.content.Loader;

import com.android.calendar.CalendarController;
import com.android.calendar.CalendarController.EventInfo;
import com.android.calendar.CalendarController.EventType;
import com.android.calendar.CalendarController.ViewType;
import com.android.calendar.theme.DynamicThemeKt;
import com.android.calendar.Event;
import com.android.calendar.Utils;
import com.android.calendar.event.CreateEventDialogFragment;
import com.android.calendar.persistence.EventSeriesKey;
import com.android.calendar.persistence.MonthHiddenEventsStore;
import com.android.calendar.calendarcommon2.Time;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;

import ws.xsoh.etar.R;

public class MonthByWeekFragment extends SimpleDayPickerFragment implements
        CalendarController.EventHandler, LoaderManager.LoaderCallbacks<Cursor>, OnScrollListener,
        OnTouchListener {
    private static final String TAG = "MonthFragment";
    private static final String TAG_EVENT_DIALOG = "event_dialog";
    // Selection and selection args for adding event queries
    private static final String WHERE_CALENDARS_VISIBLE = Calendars.VISIBLE + "=1";
    private static final String INSTANCES_SORT_ORDER = Instances.START_DAY + ","
            + Instances.START_MINUTE + "," + Instances.TITLE;
    // Half-window (in weeks) loaded on either side of the visible range when the
    // window is first established or recentered after a jump.
    private static final int WEEKS_BUFFER = 4;
    // Begin extending the cached window when the visible range comes within this
    // many weeks of either edge (prefetch-on-approach, before crossing it).
    private static final int PREFETCH_THRESHOLD_WEEKS = 4;
    // How many weeks to grow the cached window by on each extension.
    private static final int PREFETCH_CHUNK_WEEKS = 8;
    // Upper bound on the cached window span; beyond this we slide (drop weeks on
    // the side being scrolled away from) to cap memory/query cost.
    private static final int MAX_WINDOW_WEEKS = 80;
    // How long to wait after scroll stops before starting the loader
    // Using scroll duration because scroll state changes don't update
    // correctly when a scroll is triggered programmatically.
    private static final int LOADER_DELAY = 50;
    // The minimum time between requeries of the data if the db is
    // changing
    private static final int LOADER_THROTTLE_DELAY = 150;
    protected static boolean mShowDetailsInMonth = false;
    private final Time mDesiredDay = new Time();
    private final Runnable mTZUpdater = new Runnable() {
        @Override
        public void run() {
            String tz = Utils.getTimeZone(mContext, mTZUpdater);
            mSelectedDay.setTimezone(tz);
            mSelectedDay.normalize();
            mTempTime.setTimezone(tz);
            mFirstDayOfMonth.setTimezone(tz);
            mFirstDayOfMonth.normalize();
            mFirstVisibleDay.setTimezone(tz);
            mFirstVisibleDay.normalize();
            if (mAdapter != null) {
                mAdapter.refresh();
            }
        }
    };
    protected float mMinimumTwoMonthFlingVelocity;
    protected boolean mIsMiniMonth;
    protected boolean mHideDeclined;
    protected int mFirstLoadedJulianDay;
    protected int mLastLoadedJulianDay;
    // True once the cached window [mFirstLoadedJulianDay, mLastLoadedJulianDay] has
    // been established. Until then updateUri() seeds it around the visible range.
    private boolean mWindowInitialized = false;
    // Guards against launching overlapping loads (stop-refresh vs. prefetch).
    private volatile boolean mLoadInFlight = false;
    // Most recent load, including events hidden from the month view, so that changing what is
    // hidden takes effect without another query.
    private final ArrayList<Event> mLoadedEvents = new ArrayList<>();
    private int mLoadedEventsFirstJulianDay;
    private int mLoadedEventsNumDays;
    private MonthHiddenEventsStore mHiddenEventsStore;
    private final SharedPreferences.OnSharedPreferenceChangeListener mHiddenEventsListener =
            (prefs, key) -> showLoadedEvents();
    private CreateEventDialogFragment mEventDialog;
    private CursorLoader mLoader;
    private Uri mEventUri;
    private volatile boolean mShouldLoad = true;
    private final Runnable mUpdateLoader = new Runnable() {
        @Override
        public void run() {
            synchronized (this) {
                if (!mShouldLoad || mLoader == null) {
                    return;
                }
                startWindowLoad();
            }
        }
    };
    private boolean mUserScrolled = false;
    private int mEventsLoadingDelay;
    private boolean mShowCalendarControls;
    private boolean mIsDetached;
    // Used to load the events when a delay is needed
    Runnable mLoadingRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mIsDetached) {
                mLoader = (CursorLoader) LoaderManager.getInstance(MonthByWeekFragment.this)
                        .initLoader(0, null, MonthByWeekFragment.this);
            }
        }
    };
    private Handler mEventDialogHandler = new Handler() {

        @Override
        public void handleMessage(Message msg) {
            final FragmentManager manager = getParentFragmentManager();
            if (manager != null) {
                Time day = (Time) msg.obj;
                mEventDialog = new CreateEventDialogFragment(day);
                mEventDialog.show(manager, TAG_EVENT_DIALOG);
            }
        }
    };


    public MonthByWeekFragment() {
        this(System.currentTimeMillis(), true);
    }

    public MonthByWeekFragment(long initialTime, boolean isMiniMonth) {
        super(initialTime);
        mIsMiniMonth = isMiniMonth;
    }

    /**
     * Updates the uri used by the loader according to the current position of
     * the listview.
     *
     * @return The new Uri to use
     */
    private Uri updateUri() {
        SimpleWeekView child = (SimpleWeekView) mListView.getChildAt(0);
        if (child != null) {
            int firstVisible = child.getFirstJulianDay();
            // Only (re)establish the window if the visible range falls outside the
            // currently cached one (initial load or a jump). Otherwise keep the
            // window the prefetch logic has grown, so we never narrow it.
            if (!mWindowInitialized
                    || firstVisible < mFirstLoadedJulianDay
                    || firstVisible + mNumWeeks * 7 > mLastLoadedJulianDay) {
                setWindowAround(firstVisible);
            }
        } else if (!mWindowInitialized) {
            // No view yet (initial load); onCreateLoader seeded mFirstLoadedJulianDay
            // so that this expression recovers the selected day.
            setWindowAround(mFirstLoadedJulianDay + mNumWeeks * 7 / 2);
        }
        return buildUri(mFirstLoadedJulianDay, mLastLoadedJulianDay);
    }

    // Center a fresh WEEKS_BUFFER-sized window on the given (first visible) day.
    private void setWindowAround(int firstVisibleJulianDay) {
        mFirstLoadedJulianDay = firstVisibleJulianDay - WEEKS_BUFFER * 7;
        mLastLoadedJulianDay = firstVisibleJulianDay + (mNumWeeks + WEEKS_BUFFER) * 7;
        mWindowInitialized = true;
    }

    // Build the Instances content URI for a julian-day window. The -1/+1 padding
    // ensures all-day events are captured regardless of time zone.
    private Uri buildUri(int firstJulianDay, int lastJulianDay) {
        mTempTime.setJulianDay(firstJulianDay - 1);
        long start = mTempTime.toMillis();
        mTempTime.setJulianDay(lastJulianDay + 1);
        long end = mTempTime.toMillis();
        Uri.Builder builder = Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(builder, start);
        ContentUris.appendId(builder, end);
        return builder.build();
    }

    // Start (or restart) the loader over the current cached window. updateUri()
    // keeps the window unless the visible range has moved outside it.
    private void startWindowLoad() {
        synchronized (mUpdateLoader) {
            if (mLoader == null) {
                return;
            }
            stopLoader();
            mEventUri = updateUri();
            mLoader.setUri(mEventUri);
            mLoader.startLoading();
            mLoader.onContentChanged();
            mLoadInFlight = true;
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "Started loader with uri: " + mEventUri);
            }
        }
    }

    // If the cached window has grown past MAX_WINDOW_WEEKS, drop weeks from the
    // edge we're scrolling away from so total span stays bounded.
    private void slideWindowToCap() {
        int excess = (mLastLoadedJulianDay - mFirstLoadedJulianDay) - MAX_WINDOW_WEEKS * 7;
        if (excess <= 0) {
            return;
        }
        if (mIsScrollingUp) {
            mLastLoadedJulianDay -= excess;
        } else {
            mFirstLoadedJulianDay += excess;
        }
    }

    // Extract range of julian days from URI
    private void updateLoadedDays() {
        List<String> pathSegments = mEventUri.getPathSegments();
        int size = pathSegments.size();
        if (size <= 2) {
            return;
        }
        long first = Long.parseLong(pathSegments.get(size - 2));
        long last = Long.parseLong(pathSegments.get(size - 1));
        mTempTime.set(first);
        mFirstLoadedJulianDay = Time.getJulianDay(first, mTempTime.getGmtOffset());
        mTempTime.set(last);
        mLastLoadedJulianDay = Time.getJulianDay(last, mTempTime.getGmtOffset());
    }

    protected String updateWhere() {
        // TODO fix selection/selection args after b/3206641 is fixed
        String where = WHERE_CALENDARS_VISIBLE;
        if (mHideDeclined || !mShowDetailsInMonth) {
            where += " AND " + Instances.SELF_ATTENDEE_STATUS + "!="
                    + Attendees.ATTENDEE_STATUS_DECLINED;
        }
        return where;
    }

    private void stopLoader() {
        synchronized (mUpdateLoader) {
            mHandler.removeCallbacks(mUpdateLoader);
            // A stopped load won't deliver onLoadFinished, so clear the in-flight
            // guard here or prefetch would stay permanently blocked.
            mLoadInFlight = false;
            if (mLoader != null) {
                mLoader.stopLoading();
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(TAG, "Stopped loader from loading");
                }
            }
        }
    }

    @Override
    public void onAttach(Activity activity) {
        super.onAttach(activity);
        mTZUpdater.run();
        if (mAdapter != null) {
            mAdapter.setSelectedDay(mSelectedDay);
        }
        mIsDetached = false;
        mHiddenEventsStore = new MonthHiddenEventsStore(activity);
        mHiddenEventsStore.registerListener(mHiddenEventsListener);

        ViewConfiguration viewConfig = ViewConfiguration.get(activity);
        mMinimumTwoMonthFlingVelocity = viewConfig.getScaledMaximumFlingVelocity() / 2;
        Resources res = activity.getResources();
        mShowCalendarControls = Utils.getConfigBool(activity, R.bool.show_calendar_controls);
        // Synchronized the loading time of the month's events with the animation of the
        // calendar controls.
        if (mShowCalendarControls) {
            mEventsLoadingDelay = res.getInteger(R.integer.calendar_controls_animation_time);
        }
        mShowDetailsInMonth = res.getBoolean(R.bool.show_details_in_month);
    }

    @Override
    public void onDetach() {
        mIsDetached = true;
        mHiddenEventsStore.unregisterListener(mHiddenEventsListener);
        super.onDetach();
        if (mShowCalendarControls) {
            if (mListView != null) {
                mListView.removeCallbacks(mLoadingRunnable);
            }
        }
    }

    @Override
    protected void setUpAdapter() {
        mFirstDayOfWeek = Utils.getFirstDayOfWeek(mContext);
        if (mIsMiniMonth) {
            mShowWeekNumber = false;
        } else {
            mShowWeekNumber = Utils.getShowWeekNumber(mContext);
        }

        HashMap<String, Integer> weekParams = new HashMap<String, Integer>();
        weekParams.put(SimpleWeeksAdapter.WEEK_PARAMS_NUM_WEEKS, mNumWeeks);
        weekParams.put(SimpleWeeksAdapter.WEEK_PARAMS_SHOW_WEEK, mShowWeekNumber ? 1 : 0);
        weekParams.put(SimpleWeeksAdapter.WEEK_PARAMS_WEEK_START, mFirstDayOfWeek);
        weekParams.put(MonthByWeekAdapter.WEEK_PARAMS_IS_MINI, mIsMiniMonth ? 1 : 0);
        weekParams.put(SimpleWeeksAdapter.WEEK_PARAMS_JULIAN_DAY,
                Time.getJulianDay(mSelectedDay.toMillis(), mSelectedDay.getGmtOffset()));
        weekParams.put(SimpleWeeksAdapter.WEEK_PARAMS_DAYS_PER_WEEK, mDaysPerWeek);
        if (mAdapter == null) {
            mAdapter = new MonthByWeekAdapter(getActivity(), weekParams, mEventDialogHandler);
            mAdapter.registerDataSetObserver(mObserver);
        } else {
            mAdapter.updateParams(weekParams);
        }
        mAdapter.notifyDataSetChanged();
    }

    @Override
    public View onCreateView(
            LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View v;
        if (mIsMiniMonth) {
            v = inflater.inflate(R.layout.month_by_week, container, false);
        } else {
            v = inflater.inflate(R.layout.full_month_by_week, container, false);
        }
        mDayNamesHeader = (ViewGroup) v.findViewById(R.id.day_names);
        return v;
    }

    @Override
    public void onActivityCreated(Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);
        mListView.setSelector(new StateListDrawable());
        mListView.setOnTouchListener(this);

        if (!mIsMiniMonth) {
            mListView.setBackgroundColor(DynamicThemeKt.getColor(getActivity(), "month_bgcolor"));
        }

        // To get a smoother transition when showing this fragment, delay loading of events until
        // the fragment is expended fully and the calendar controls are gone.
        if (Utils.isCalendarPermissionGranted(mContext, true) && !mIsMiniMonth) {
            if (mShowCalendarControls) {
                mListView.postDelayed(mLoadingRunnable, mEventsLoadingDelay);
            } else {
                mLoader = (CursorLoader) LoaderManager.getInstance(MonthByWeekFragment.this)
                        .initLoader(0, null, this);
            }
        }
        mAdapter.setListView(mListView);
    }

    @Override
    protected void setUpHeader() {
        if (mIsMiniMonth) {
            super.setUpHeader();
            return;
        }

        mDayLabels = new String[7];
        for (int i = Calendar.SUNDAY; i <= Calendar.SATURDAY; i++) {
            mDayLabels[i - Calendar.SUNDAY] = DateUtils.getDayOfWeekString(i,
                    DateUtils.LENGTH_MEDIUM).toUpperCase();
        }
    }

    // TODO
    @NonNull
    @Override
    public Loader<Cursor> onCreateLoader(int id, Bundle args) {
        CursorLoader loader;
        synchronized (mUpdateLoader) {
            mFirstLoadedJulianDay =
                    Time.getJulianDay(mSelectedDay.toMillis(), mSelectedDay.getGmtOffset())
                    - (mNumWeeks * 7 / 2);
            // Force updateUri() to (re)establish a consistent window around the
            // seeded day; a retained instance could otherwise carry a stale window.
            mWindowInitialized = false;
            mEventUri = updateUri();
            String where = updateWhere();

            loader = new CursorLoader(
                    requireActivity(), mEventUri, Event.EVENT_PROJECTION, where,
                    null /* WHERE_CALENDARS_SELECTED_ARGS */, INSTANCES_SORT_ORDER);
            loader.setUpdateThrottle(LOADER_THROTTLE_DELAY);
        }
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "Returning new loader with uri: " + mEventUri);
        }
        return loader;
    }

    @Override
    public void doResumeUpdates() {
        mFirstDayOfWeek = Utils.getFirstDayOfWeek(mContext);
        if (mIsMiniMonth) {
            mShowWeekNumber = false;
        } else {
            mShowWeekNumber = Utils.getShowWeekNumber(mContext);
        }
        boolean prevHideDeclined = mHideDeclined;
        mHideDeclined = Utils.getHideDeclinedEvents(mContext);
        if (prevHideDeclined != mHideDeclined && mLoader != null) {
            mLoader.setSelection(updateWhere());
        }
        mDaysPerWeek = Utils.getMDaysPerWeek(mContext);
        updateHeader();
        mAdapter.setSelectedDay(mSelectedDay);
        mTZUpdater.run();
        mTodayUpdater.run();
        goTo(mSelectedDay.toMillis(), false, true, false);
    }

    @Override
    public void onLoadFinished(@NonNull Loader<Cursor> loader, Cursor data) {
        synchronized (mUpdateLoader) {
            // A result is back: this load is no longer in flight, so the next
            // edge-approach is free to launch an extension.
            mLoadInFlight = false;
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "Found " + data.getCount() + " cursor entries for uri " + mEventUri);
            }
            CursorLoader cLoader = (CursorLoader) loader;
            if (mEventUri == null) {
                mEventUri = cLoader.getUri();
                updateLoadedDays();
            }
            if (cLoader.getUri().compareTo(mEventUri) != 0) {
                // We've started a new query since this loader ran so ignore the
                // result
                return;
            }
            mLoadedEvents.clear();
            Event.buildEventsFromCursor(
                    mLoadedEvents, data, mContext, mFirstLoadedJulianDay, mLastLoadedJulianDay);
            mLoadedEventsFirstJulianDay = mFirstLoadedJulianDay;
            mLoadedEventsNumDays = mLastLoadedJulianDay - mFirstLoadedJulianDay + 1;
            linkHiddenEventsToSyncIds();
            showLoadedEvents();
        }
    }

    private void linkHiddenEventsToSyncIds() {
        List<EventSeriesKey> keys = new ArrayList<>(mLoadedEvents.size());
        for (Event event : mLoadedEvents) {
            keys.add(event.seriesKey);
        }
        mHiddenEventsStore.linkSyncIds(keys);
    }

    // Pass the loaded events to the adapter, leaving out those hidden from the month view.
    private void showLoadedEvents() {
        if (mAdapter == null || mLoadedEventsNumDays == 0) {
            return;
        }
        boolean showHidden = mHiddenEventsStore.getShowHidden();
        List<EventSeriesKey> hiddenKeys = mHiddenEventsStore.getHiddenKeys();
        ArrayList<Event> events = new ArrayList<>(mLoadedEvents.size());
        ArrayList<Event> hiddenEvents = new ArrayList<>();
        for (Event event : mLoadedEvents) {
            boolean draw = showHidden || !isHidden(event, hiddenKeys);
            (draw ? events : hiddenEvents).add(event);
        }
        ((MonthByWeekAdapter) mAdapter).setEvents(
                mLoadedEventsFirstJulianDay, mLoadedEventsNumDays, events, hiddenEvents);
    }

    private static boolean isHidden(Event event, List<EventSeriesKey> hiddenKeys) {
        for (EventSeriesKey key : hiddenKeys) {
            if (key.matches(event.seriesKey)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onLoaderReset(@NonNull Loader<Cursor> loader) {
    }

    @Override
    public void eventsChanged() {
        // TODO remove this after b/3387924 is resolved
        if (mLoader != null) {
            mLoader.forceLoad();
        }
    }

    @Override
    public long getSupportedEventTypes() {
        return EventType.GO_TO | EventType.EVENTS_CHANGED;
    }

    @Override
    public void handleEvent(EventInfo event) {
        if (event.eventType == EventType.GO_TO) {
            boolean animate = true;
            if (mDaysPerWeek * mNumWeeks * 2 < Math.abs(
                    Time.getJulianDay(event.selectedTime.toMillis(), event.selectedTime.getGmtOffset())
                    - Time.getJulianDay(mFirstVisibleDay.toMillis(), mFirstVisibleDay.getGmtOffset())
                    - mDaysPerWeek * mNumWeeks / 2)) {
                animate = false;
            }
            mDesiredDay.set(event.selectedTime);
            mDesiredDay.normalize();
            boolean animateToday = (event.extraLong & CalendarController.EXTRA_GOTO_TODAY) != 0;
            boolean delayAnimation = goTo(event.selectedTime.toMillis(), animate, true, false);
            if (animateToday) {
                // If we need to flash today start the animation after any
                // movement from listView has ended.
                mHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        ((MonthByWeekAdapter) mAdapter).animateToday();
                        mAdapter.notifyDataSetChanged();
                    }
                }, delayAnimation ? GOTO_SCROLL_DURATION : 0);
            }
        } else if (event.eventType == EventType.EVENTS_CHANGED) {
            eventsChanged();
        }
    }

    @Override
    protected void setMonthDisplayed(Time time, boolean updateHighlight) {
        super.setMonthDisplayed(time, updateHighlight);
        if (!mIsMiniMonth) {
            boolean useSelected = false;
            if (time.getYear() == mDesiredDay.getYear() && time.getMonth() == mDesiredDay.getMonth()) {
                mSelectedDay.set(mDesiredDay);
                mAdapter.setSelectedDay(mDesiredDay);
                useSelected = true;
            } else {
                mSelectedDay.set(time);
                mAdapter.setSelectedDay(time);
            }
            CalendarController controller = CalendarController.getInstance(mContext);
            if (mSelectedDay.getMinute() >= 30) {
                mSelectedDay.setMinute(30);
            } else {
                mSelectedDay.setMinute(0);
            }
            long newTime = mSelectedDay.normalize();
            if (newTime != controller.getTime() && mUserScrolled) {
                long offset = useSelected ? 0 : DateUtils.WEEK_IN_MILLIS * mNumWeeks / 3;
                controller.setTime(newTime + offset);
            }
            controller.sendEvent(this, EventType.UPDATE_TITLE, time, time, time, -1,
                    ViewType.CURRENT, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_NO_MONTH_DAY
                            | DateUtils.FORMAT_SHOW_YEAR, null, null);
        }
    }

    @Override
    public void onScroll(
            AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
        super.onScroll(view, firstVisibleItem, visibleItemCount, totalItemCount);
        // Prefetch-on-approach: as the visible range nears either edge of the cached
        // window, extend that edge and load the wider window in the background so the
        // new weeks are present before they scroll into view.
        if (mIsMiniMonth || !mWindowInitialized || mLoadInFlight) {
            return;
        }
        SimpleWeekView child = (SimpleWeekView) view.getChildAt(0);
        if (child == null) {
            return;
        }
        int firstVisible = child.getFirstJulianDay();
        int lastVisible = firstVisible + mNumWeeks * 7;
        int threshold = PREFETCH_THRESHOLD_WEEKS * 7;
        boolean extended = false;
        if (firstVisible - mFirstLoadedJulianDay < threshold) {
            mFirstLoadedJulianDay -= PREFETCH_CHUNK_WEEKS * 7;
            extended = true;
        }
        if (mLastLoadedJulianDay - lastVisible < threshold) {
            mLastLoadedJulianDay += PREFETCH_CHUNK_WEEKS * 7;
            extended = true;
        }
        if (extended) {
            slideWindowToCap();
            startWindowLoad();
        }
    }

    @Override
    public void onScrollStateChanged(AbsListView view, int scrollState) {

        synchronized (mUpdateLoader) {
            if (scrollState != OnScrollListener.SCROLL_STATE_IDLE) {
                mShouldLoad = false;
                stopLoader();
                mDesiredDay.set(System.currentTimeMillis());
            } else {
                mHandler.removeCallbacks(mUpdateLoader);
                mShouldLoad = true;
                mHandler.postDelayed(mUpdateLoader, LOADER_DELAY);
            }
        }
        if (scrollState == OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) {
            mUserScrolled = true;
        }

        mScrollStateChangedRunnable.doScrollStateChange(view, scrollState);
    }

    @Override
    public boolean onTouch(View v, MotionEvent event) {
        mDesiredDay.set(System.currentTimeMillis());
        return false;
        // TODO post a cleanup to push us back onto the grid if something went
        // wrong in a scroll such as the user stopping the view but not
        // scrolling
    }
}
