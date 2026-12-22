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

import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView

internal class LogTailScroller(private val list: RecyclerView) {
    private companion object {
        const val MIN_SCROLL_DURATION_MS = 250
    }

    private var pendingLayout: OneShotPreDrawListener? = null
    private var animating = false
    private var completed: (() -> Unit)? = null

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE && animating) {
                animating = false
                val callback = completed
                completed = null
                callback?.invoke()
            }
        }
    }

    init {
        list.addOnScrollListener(scrollListener)
    }

    fun close() {
        cancel()
        list.removeOnScrollListener(scrollListener)
    }

    fun cancel(stopScrolling: Boolean = true) {
        pendingLayout?.removeListener()
        pendingLayout = null
        completed = null
        animating = false
        if (stopScrolling) {
            list.stopScroll()
        }
    }

    fun follow(isCurrent: () -> Boolean, animate: Boolean = true, onFinished: () -> Unit) {
        cancel()
        val manager = list.layoutManager as? LinearLayoutManager ?: return
        val last = (list.adapter?.itemCount ?: 0) - 1
        if (last < 0 || !isCurrent()) {
            onFinished()
            return
        }
        val anchor = manager.findViewByPosition(manager.findFirstVisibleItemPosition())
        val position = anchor?.let { list.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
        val smooth = animate && anchor != null && position != RecyclerView.NO_POSITION
        completed = {
            if (isCurrent()) {
                onFinished()
            }
        }
        pendingLayout = list.doOnPreDraw {
            pendingLayout = null
            if (!isCurrent()) {
                completed = null
                return@doOnPreDraw
            }
            if (smooth && list.canScrollVertically(1)) {
                val scroller = object : LinearSmoothScroller(list.context) {
                    override fun getVerticalSnapPreference() = SNAP_TO_END

                    override fun calculateTimeForDeceleration(dx: Int) =
                        super.calculateTimeForDeceleration(dx).coerceAtLeast(MIN_SCROLL_DURATION_MS)
                }
                animating = true
                scroller.targetPosition = last
                manager.startSmoothScroll(scroller)
            } else {
                val callback = completed
                completed = null
                callback?.invoke()
            }
        }
        if (smooth) {
            // Keep the visible content in place while the diff is laid out, including head eviction.
            manager.scrollToPositionWithOffset(position, manager.getDecoratedTop(requireNotNull(anchor)) - list.paddingTop)
        } else {
            list.scrollToPosition(last)
        }
    }
}
