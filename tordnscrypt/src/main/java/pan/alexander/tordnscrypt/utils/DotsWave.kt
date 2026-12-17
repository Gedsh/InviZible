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

package pan.alexander.tordnscrypt.utils

import android.text.SpannableString
import android.text.Spanned
import android.text.SpannedString
import android.text.style.SuperscriptSpan

object DotsWave {
    const val DOT_COUNT = 35
    const val FRAME_INTERVAL_MS = 100L
    private val frames = Array(DOT_COUNT) { index ->
        val frame = SpannableString(".".repeat(DOT_COUNT))
        frame.setSpan(SuperscriptSpan(), index, index + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        SpannedString(frame)
    }

    @JvmStatic
    fun frame(index: Int): SpannedString = frames[index % DOT_COUNT]
}
