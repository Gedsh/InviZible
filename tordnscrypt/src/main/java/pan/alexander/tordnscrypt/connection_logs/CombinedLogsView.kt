/*
    This file is part of InviZible Pro.

    InviZible Pro is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    InviZible Pro is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with InviZible Pro.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2019-2025 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.connection_logs

import android.content.SharedPreferences
import android.text.SpannedString
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.TopFragment
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode.PROXY_MODE
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS

class CombinedLogsView(
    private val list: RecyclerView,
    private val presenter: ConnectionLogsPresenter,
    private val autoScrollChanged: AutoScrollListener
) : ConnectionLogsPresenter.View {
    fun interface AutoScrollListener {
        fun onAutoScrollChanged(allowed: Boolean)
    }

    private val preferences = PreferenceManager.getDefaultSharedPreferences(list.context)
    private val connections = ConnectionLogsAdapter(textSize())
    private var moduleText = SpannedString("")
    private var defaultText = true
    private var rows: List<ConnectionLogRow> = emptyList()
    private var active = false
    @Volatile private var generation = 0L
    private var followingUpdate = false
    private var pendingDisplayed: (() -> Unit)? = null
    private var renderVersion = 0L
    private val tailScroller = LogTailScroller(list)
    private val preferenceChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == CONNECTION_LOGS) {
            generation++
            presenter.setLoggingEnabled(loggingEnabled())
        }
    }
    private val scroll = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                tailScroller.cancel(stopScrolling = false)
                followingUpdate = false
            }
            updateAutoScroll()
        }

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            updateAutoScroll()
        }
    }
    private val zoom = ScaleGestureDetector(list.context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val minimum = list.resources.getDimension(R.dimen.fragment_log_text_size)
                TopFragment.logsTextSize = (textSize() * detector.scaleFactor)
                    .coerceIn(minimum, minimum * 1.5f)
                setTextSize(TopFragment.logsTextSize)
                return true
            }
        })
    private val touch = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
            zoom.onTouchEvent(event)
            return event.pointerCount >= 2 || zoom.isInProgress
        }

        override fun onTouchEvent(rv: RecyclerView, event: MotionEvent) {
            zoom.onTouchEvent(event)
        }
    }

    init {
        list.isFocusableInTouchMode = false
        list.layoutManager = LinearLayoutManager(list.context).apply { stackFromEnd = true }
        list.adapter = connections
        list.itemAnimator = null
        list.addOnScrollListener(scroll)
        list.addOnItemTouchListener(touch)
        list.setOnKeyListener { _, keyCode, event ->
            val direction = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> -1
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                else -> 0
            }
            if (event.action == KeyEvent.ACTION_DOWN && direction != 0
                && list.canScrollVertically(direction)) {
                tailScroller.cancel()
                followingUpdate = false
                list.smoothScrollBy(0, direction * (list.height / 2).coerceAtLeast(1))
                true
            } else {
                false
            }
        }
    }

    fun start() {
        if (active) {
            return
        }
        active = true
        generation++
        setTextSize(textSize())
        updateAutoScroll()
        preferences.registerOnSharedPreferenceChangeListener(preferenceChanged)
        presenter.onResume(this, loggingEnabled())
    }

    fun stop() {
        tailScroller.cancel()
        active = false
        generation++
        renderVersion++
        followingUpdate = false
        pendingDisplayed = null
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceChanged)
        presenter.onPause()
        rows = connections.currentList.filterIsInstance<ConnectionLogRow>()
        connections.submitList(connections.currentList)
    }

    fun close() {
        stop()
        tailScroller.close()
        list.removeOnScrollListener(scroll)
        list.removeOnItemTouchListener(touch)
        list.setOnKeyListener(null)
        list.adapter = null
        connections.submitList(emptyList())
        rows = emptyList()
        moduleText = SpannedString("")
    }

    fun setModuleText(text: CharSequence, isDefault: Boolean) {
        moduleText = SpannedString.valueOf(text)
        defaultText = isDefault
        val follow = active && presenter.isAutoScrollAllowed()
        if (follow) {
            followingUpdate = true
        }
        render(follow)
    }

    fun setTextSize(size: Float) {
        connections.setTextSize(size)
    }

    private fun render(follow: Boolean) {
        val items = ArrayList<ConnectionLogItem>(rows.size + 1)
        if (moduleText.isNotEmpty() && !(defaultText && rows.isNotEmpty())) {
            items.add(DnsCryptLogRow(moduleText))
        }
        items.addAll(rows)
        val version = ++renderVersion
        connections.submitList(items) {
            if (version != renderVersion) {
                return@submitList
            }
            val displayed = pendingDisplayed
            pendingDisplayed = null
            displayed?.invoke()
            if (follow && active) {
                scrollToBottom()
            }
        }
    }

    fun scrollToBottom() {
        if (!active || !presenter.isAutoScrollAllowed()) {
            return
        }
        followingUpdate = true
        val version = generation
        tailScroller.follow(
            isCurrent = { active && version == generation && presenter.isAutoScrollAllowed() },
            onFinished = {
                followingUpdate = false
                updateAutoScroll()
            }
        )
    }

    private fun updateAutoScroll() {
        if (followingUpdate) {
            return
        }
        val allowed = !list.canScrollVertically(1) || !list.canScrollVertically(-1)
        if (!allowed && presenter.isAutoScrollAllowed()) {
            generation++
            pendingDisplayed = null
            renderVersion++
            rows = connections.currentList.filterIsInstance<ConnectionLogRow>()
            connections.submitList(connections.currentList)
        }
        presenter.setAutoScroll(allowed)
        autoScrollChanged.onAutoScrollChanged(allowed)
    }

    override fun showConnectionRecords(records: List<ConnectionLogRow>, onDisplayed: () -> Unit) {
        val version = generation
        list.post {
            if (!active || version != generation
                || records.isNotEmpty() && !presenter.isAutoScrollAllowed()) {
                return@post
            }
            rows = if (presenter.isLoggingActive()) records else emptyList()
            followingUpdate = true
            pendingDisplayed = onDisplayed
            render(follow = true)
        }
    }

    private fun textSize() = TopFragment.logsTextSize.takeIf { it > 0 }
        ?: list.resources.getDimension(R.dimen.fragment_log_text_size)

    private fun loggingEnabled() = preferences.getBoolean(CONNECTION_LOGS, true)
        && ModulesStatus.getInstance().mode != PROXY_MODE
}
