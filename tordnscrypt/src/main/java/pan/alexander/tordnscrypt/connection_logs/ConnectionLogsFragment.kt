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
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.text.HtmlCompat
import androidx.fragment.app.Fragment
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

class ConnectionLogsFragment : Fragment(), ConnectionLogsPresenter.View,
    ViewTreeObserver.OnScrollChangedListener {
    @Inject lateinit var presenter: ConnectionLogsPresenter
    @Inject @Named(SharedPreferencesModule.DEFAULT_PREFERENCES_NAME)
    lateinit var defaultPreferences: Lazy<SharedPreferences>
    private var binding: FragmentConnectionLogsBinding? = null
    private var zoom: ScaleGestureDetector? = null
    @Volatile private var displayVersion = 0L
    private var hasRecords = false
    private var waitingForRecords = false
    private var dotIndex = 0
    private val loggingPreferenceChanged = SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
        if (CONNECTION_LOGS == key) {
            displayVersion++
            presenter.setLoggingEnabled(preferences.getBoolean(CONNECTION_LOGS, true))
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

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val currentBinding = FragmentConnectionLogsBinding.inflate(inflater, container, false)
        binding = currentBinding
        return currentBinding.root
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        hasRecords = false
        showEmptyLog()
        binding?.svConnectionLog?.viewTreeObserver?.addOnScrollChangedListener(this)
        zoom = ScaleGestureDetector(requireContext(), object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val minimum = resources.getDimension(R.dimen.fragment_log_text_size)
                val current = TopFragment.logsTextSize.takeIf { it > 0 } ?: minimum
                TopFragment.logsTextSize = (current * detector.scaleFactor).coerceIn(minimum, minimum * 1.5f)
                updateTextSize()
                return true
            }
        })
        binding?.svConnectionLog?.setOnTouchListener { _, event ->
            if (event.pointerCount >= 2 || zoom?.isInProgress == true) {
                zoom?.onTouchEvent(event)
                true
            } else {
                false
            }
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
        defaultPreferences.get().unregisterOnSharedPreferenceChangeListener(loggingPreferenceChanged)
        displayVersion++
        if (::presenter.isInitialized) {
            presenter.onPause()
        }
        super.onPause()
        hasRecords = false
        showEmptyLog()
        binding?.tvConnectionLog?.removeCallbacks(dotsWaveAnimation)
    }

    override fun onScrollChanged() {
        if (::presenter.isInitialized) {
            binding?.svConnectionLog?.let {
                val autoScrollAllowed = !it.canScrollVertically(1) || !it.canScrollVertically(-1)
                presenter.setAutoScroll(autoScrollAllowed)
                if (!autoScrollAllowed) {
                    displayVersion++
                }
            }
        }
    }

    override fun showConnectionRecords(html: String, onDisplayed: () -> Unit) {
        val currentView = view ?: return
        val version = displayVersion
        currentView.post {
            if (view !== currentView || version != displayVersion || !isResumed
                || !presenter.isActive()
                || html.isNotBlank() && !presenter.isAutoScrollAllowed()) {
                return@post
            }
            val currentBinding = binding ?: return@post
            val records = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY)
            hasRecords = records.isNotBlank()
            if (!hasRecords) {
                showEmptyLog()
                onDisplayed()
                return@post
            }
            currentBinding.tvConnectionLog.removeCallbacks(dotsWaveAnimation)
            updateTextSize()
            currentBinding.tvConnectionLog.gravity = Gravity.BOTTOM or Gravity.START
            currentBinding.tvConnectionLog.setTextIsSelectable(true)
            currentBinding.tvConnectionLog.text = records
            onDisplayed()
            val currentScroll = currentBinding.svConnectionLog
            currentScroll.post {
                if (view === currentView && version == displayVersion && isResumed
                    && presenter.isAutoScrollAllowed()) {
                    currentScroll.computeScroll()
                    val lastChild = currentScroll.getChildAt(currentScroll.childCount - 1)
                    if (lastChild != null) {
                        val remaining = lastChild.bottom + currentScroll.paddingBottom -
                            (currentScroll.scrollY + currentScroll.height)
                        if (remaining > 0) {
                            currentScroll.smoothScrollBy(0, remaining)
                        }
                    }
                }
            }
        }
    }

    private fun updateTextSize() {
        val logTextSize = TopFragment.logsTextSize.takeIf { it > 0 }
            ?: resources.getDimension(R.dimen.fragment_log_text_size)
        binding?.tvConnectionLog?.setTextSize(TypedValue.COMPLEX_UNIT_PX,
            if (!hasRecords && waitingForRecords) {
                logTextSize * 1.5f
            } else {
                logTextSize
            }
        )
    }

    private fun showEmptyLog() {
        waitingForRecords = presenter.isLoggingActive()
        updateTextSize()
        binding?.tvConnectionLog?.let {
            it.removeCallbacks(dotsWaveAnimation)
            it.gravity = Gravity.CENTER
            it.setTextIsSelectable(false)
            it.text = if (waitingForRecords) {
                DotsWave.frame(dotIndex)
            } else {
                getString(R.string.tvConnectionLogIdle)
            }
            if (isResumed && waitingForRecords) {
                it.postDelayed(dotsWaveAnimation, DotsWave.FRAME_INTERVAL_MS)
            }
        }
        if (::presenter.isInitialized) {
            presenter.onLoggingStateChanged(waitingForRecords)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onDestroyView() {
        binding?.tvConnectionLog?.removeCallbacks(dotsWaveAnimation)
        if (::presenter.isInitialized) {
            presenter.onPause()
        }
        binding?.svConnectionLog?.let {
            it.setOnTouchListener(null)
            if (it.viewTreeObserver.isAlive) {
                it.viewTreeObserver.removeOnScrollChangedListener(this)
            }
        }
        binding = null
        zoom = null
        super.onDestroyView()
    }
}
