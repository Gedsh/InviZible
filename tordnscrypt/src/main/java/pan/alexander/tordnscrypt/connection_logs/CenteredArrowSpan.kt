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

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.style.ReplacementSpan
import kotlin.math.ceil

internal class CenteredArrowSpan : ReplacementSpan() {
    private val bounds = Rect()

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?
    ): Int = ceil(paint.measureText(text, start, end)).toInt()

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int, bottom: Int,
        paint: Paint
    ) {
        val arrow = end - 1
        val prefixWidth = paint.measureText(text, start, arrow)
        if (start < arrow) {
            canvas.drawText(text, start, arrow, x, y.toFloat(), paint)
        }
        paint.getTextBounds("x", 0, 1, bounds)
        val textBodyCenter = bounds.exactCenterY()
        paint.getTextBounds("→", 0, 1, bounds)
        canvas.drawText("→", x + prefixWidth, y + textBodyCenter - bounds.exactCenterY(), paint)
    }
}
