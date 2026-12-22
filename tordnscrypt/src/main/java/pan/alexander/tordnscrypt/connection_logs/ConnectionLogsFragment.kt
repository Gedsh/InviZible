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

    Copyright 2019-2026 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.connection_logs

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.Lazy
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.TopFragment
import pan.alexander.tordnscrypt.databinding.FragmentConnectionLogsBinding
import pan.alexander.tordnscrypt.di.SharedPreferencesModule
import pan.alexander.tordnscrypt.utils.DotsWave
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS
import javax.inject.Inject
import javax.inject.Named

class ConnectionLogsFragment : Fragment(), ConnectionLogsPresenter.View {
    @Inject
    lateinit var presenter: ConnectionLogsPresenter

    @Inject
    @Named(SharedPreferencesModule.DEFAULT_PREFERENCES_NAME)
    lateinit var defaultPreferences: Lazy<SharedPreferences>
    private var binding: FragmentConnectionLogsBinding? = null
    private var adapter: ConnectionLogsAdapter? = null
    private var zoom: ScaleGestureDetector? = null
    private var tailScroller: LogTailScroller? = null
    @Volatile
    private var displayVersion = 0L
    private var listVersion = 0L
    private var displayedRows: List<ConnectionLogRow> = emptyList()
    private var followingUpdate = false
    private var hasRecords = false
    private var waitingForRecords = false
    private var dotIndex = 0
    private val pinchListener = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(
            rv: RecyclerView,
            event: android.view.MotionEvent
        ): Boolean {
            zoom?.onTouchEvent(event)
            return event.pointerCount >= 2 || zoom?.isInProgress == true
        }

        override fun onTouchEvent(rv: RecyclerView, event: android.view.MotionEvent) {
            zoom?.onTouchEvent(event)
        }
    }
    private val loggingPreferenceChanged =
        SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
            if (CONNECTION_LOGS == key) {
                displayVersion++
                presenter.setLoggingEnabled(preferences.getBoolean(CONNECTION_LOGS, true))
            }
        }
    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                tailScroller?.cancel(stopScrolling = false)
                followingUpdate = false
            }
            if (!followingUpdate) {
                onScrollChanged()
            }
        }

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (!followingUpdate) {
                onScrollChanged()
            }
        }
    }
    private val dotsWaveAnimation = object : Runnable {
        override fun run() {
            val currentText = binding?.tvConnectionLog ?: return
            if (!isResumed || hasRecords) {
                return
            }
            if (!presenter.isLoggingActive()) {
                showEmptyLog()
                return
            }
            dotIndex = (dotIndex + 1) % DotsWave.DOT_COUNT
            currentText.text = DotsWave.frame(dotIndex)
            currentText.postDelayed(this, DotsWave.FRAME_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        App.instance.subcomponentsManager.initLogReaderDaggerSubcomponent().inject(this)
        super.onCreate(savedInstanceState)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val currentBinding = FragmentConnectionLogsBinding.inflate(inflater, container, false)
        binding = currentBinding
        return currentBinding.root
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        hasRecords = false
        val currentBinding = binding ?: return
        adapter = ConnectionLogsAdapter(logTextSize())
        currentBinding.rvConnectionLog.apply {
            layoutManager = LinearLayoutManager(context).apply { stackFromEnd = true }
            adapter = this@ConnectionLogsFragment.adapter
            itemAnimator = null
            addOnScrollListener(scrollListener)
        }
        tailScroller = LogTailScroller(currentBinding.rvConnectionLog)
        showEmptyLog()
        zoom = ScaleGestureDetector(
            requireContext(),
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val minimum = resources.getDimension(R.dimen.fragment_log_text_size)
                    TopFragment.logsTextSize =
                        (logTextSize() * detector.scaleFactor).coerceIn(minimum, minimum * 1.5f)
                    updateTextSize()
                    return true
                }
            })
        currentBinding.rvConnectionLog.addOnItemTouchListener(pinchListener)
        currentBinding.tvConnectionLog.setOnTouchListener { _, event ->
            zoom?.onTouchEvent(event)
            event.pointerCount >= 2 || zoom?.isInProgress == true
        }
        updateTextSize()
    }

    override fun onResume() {
        super.onResume()
        displayVersion++
        updateTextSize()
        onScrollChanged()
        defaultPreferences.get().registerOnSharedPreferenceChangeListener(loggingPreferenceChanged)
        presenter.onResume(this, defaultPreferences.get().getBoolean(CONNECTION_LOGS, true))
        if (!hasRecords) {
            showEmptyLog()
        }
    }

    override fun onPause() {
        defaultPreferences.get()
            .unregisterOnSharedPreferenceChangeListener(loggingPreferenceChanged)
        displayVersion++
        presenter.onPause()
        super.onPause()
        clearRows()
        showEmptyLog()
        binding?.tvConnectionLog?.removeCallbacks(dotsWaveAnimation)
    }

    fun onScrollChanged() {
        val list = binding?.rvConnectionLog ?: return
        val allowed = !hasRecords || !list.canScrollVertically(1) || !list.canScrollVertically(-1)
        if (!allowed && presenter.isAutoScrollAllowed()) {
            displayVersion++
            listVersion++
            followingUpdate = false
            // Resubmitting the committed list invalidates an in-flight diff.
            adapter?.submitList(displayedRows)
        }
        presenter.setAutoScroll(allowed)
    }

    override fun showConnectionRecords(records: List<ConnectionLogRow>, onDisplayed: () -> Unit) {
        val currentView = view ?: return
        val version = displayVersion
        currentView.post {
            if (view !== currentView
                || version != displayVersion
                || !isResumed
                || !presenter.isActive()
                || records.isNotEmpty() && !presenter.isAutoScrollAllowed()
            ) {
                return@post
            }
            val currentBinding = binding ?: return@post
            if (records.isEmpty()) {
                clearRows()
                showEmptyLog()
                onDisplayed()
                return@post
            }
            val animate = hasRecords
            currentBinding.rvConnectionLog.preserveFocusAfterLayout = animate
            followingUpdate = true
            val update = ++listVersion
            adapter?.submitList(records) {
                if (view !== currentView
                    || version != displayVersion
                    || update != listVersion
                    || !isResumed
                ) {
                    return@submitList
                }
                displayedRows = records
                hasRecords = true
                currentBinding.tvConnectionLog.removeCallbacks(dotsWaveAnimation)
                currentBinding.tvConnectionLog.visibility = View.GONE
                currentBinding.rvConnectionLog.visibility = View.VISIBLE
                onDisplayed()
                tailScroller?.follow(
                    isCurrent = {
                        view === currentView && version == displayVersion && update == listVersion
                            && isResumed && presenter.isAutoScrollAllowed()
                    },
                    animate = animate,
                    onFinished = {
                        currentBinding.rvConnectionLog.preserveFocusAfterLayout = true
                        followingUpdate = false
                        onScrollChanged()
                    }
                )
            }
        }
    }

    private fun clearRows() {
        tailScroller?.cancel()
        binding?.rvConnectionLog?.preserveFocusAfterLayout = true
        listVersion++
        hasRecords = false
        followingUpdate = false
        displayedRows = emptyList()
        adapter?.submitList(emptyList())
    }

    private fun logTextSize() = TopFragment.logsTextSize.takeIf { it > 0 }
        ?: resources.getDimension(R.dimen.fragment_log_text_size)

    private fun updateTextSize() {
        val size = logTextSize()
        adapter?.setTextSize(size)
        binding?.tvConnectionLog?.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            if (waitingForRecords) size * 1.5f else size
        )
    }

    private fun showEmptyLog() {
        waitingForRecords = presenter.isLoggingActive()
        updateTextSize()
        binding?.rvConnectionLog?.visibility = View.GONE
        binding?.tvConnectionLog?.let {
            it.visibility = View.VISIBLE
            it.removeCallbacks(dotsWaveAnimation)
            it.text = if (waitingForRecords) {
                DotsWave.frame(dotIndex)
            } else {
                getString(R.string.tvConnectionLogIdle)
            }
            if (isResumed && waitingForRecords) {
                it.postDelayed(dotsWaveAnimation, DotsWave.FRAME_INTERVAL_MS)
            }
        }
        presenter.onLoggingStateChanged(waitingForRecords)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onDestroyView() {
        displayVersion++
        binding?.tvConnectionLog?.removeCallbacks(dotsWaveAnimation)
        presenter.onPause()
        binding?.rvConnectionLog?.apply {
            removeOnScrollListener(scrollListener)
            removeOnItemTouchListener(pinchListener)
            adapter = null
        }
        binding?.tvConnectionLog?.setOnTouchListener(null)
        clearRows()
        tailScroller?.close()
        adapter = null
        tailScroller = null
        binding = null
        zoom = null
        super.onDestroyView()
    }
}
