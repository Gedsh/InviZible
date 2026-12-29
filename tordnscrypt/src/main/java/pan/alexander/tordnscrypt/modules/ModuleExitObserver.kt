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

package pan.alexander.tordnscrypt.modules

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModuleExitObserver @Inject constructor() {
    fun interface Listener {
        fun onModuleExit(thread: Thread)
    }

    private var listener: Listener? = null
    private val pendingExits = mutableMapOf<String, Thread>()

    @Synchronized
    fun register(listener: Listener) {
        this.listener = listener
        pendingExits.values.forEach { listener.onModuleExit(it) }
        pendingExits.clear()
    }

    @Synchronized
    fun unregister(listener: Listener) {
        if (this.listener === listener) {
            this.listener = null
        }
    }

    @Synchronized
    fun notifyExit(thread: Thread) {
        val listener = listener
        if (listener != null) {
            listener.onModuleExit(thread)
        } else if (thread.isAlive) {
            // At most one pending exit for each of the three module thread names.
            pendingExits[thread.name] = thread
        }
    }
}
