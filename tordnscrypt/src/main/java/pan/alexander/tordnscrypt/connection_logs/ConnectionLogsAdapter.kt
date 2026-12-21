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

import android.graphics.Typeface
import android.content.res.ColorStateList
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import pan.alexander.tordnscrypt.databinding.ItemConnectionLogBinding
import pan.alexander.tordnscrypt.databinding.ItemConnectionLogPartBinding
import kotlin.math.roundToInt

class ConnectionLogsAdapter(private var textSize: Float) :
    ListAdapter<ConnectionLogRow, ConnectionLogsAdapter.Holder>(RowsDiff) {

    fun setTextSize(size: Float) {
        if (textSize != size) {
            textSize = size
            notifyItemRangeChanged(0, itemCount, size)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemConnectionLogBinding.inflate(LayoutInflater.from(parent.context), parent, false), parent
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position), textSize)
    }

    class Holder(private val binding: ItemConnectionLogBinding, private val list: ViewGroup) :
        RecyclerView.ViewHolder(binding.root) {
        private val parts = ArrayList<ItemConnectionLogPartBinding>()

        fun bind(row: ConnectionLogRow, size: Float) {
            while (parts.size < row.parts.size) {
                val part = ItemConnectionLogPartBinding.inflate(
                    LayoutInflater.from(itemView.context),
                    binding.root,
                    false
                )
                part.root.id = View.generateViewId()
                binding.root.addView(part.root)
                parts.add(part)
            }
            val color = ContextCompat.getColor(itemView.context, row.color)
            val width = (list.width - list.paddingLeft - list.paddingRight).coerceAtLeast(1)
            for ((index, part) in parts.withIndex()) {
                val value = row.parts.getOrNull(index)
                part.root.visibility = if (value == null) View.GONE else View.VISIBLE
                part.root.tag = value?.field
                bindIcon(part, value?.icon, size, color)
                if (value == null) {
                    part.field.text = ""
                    part.field.tag = null
                    part.separator.text = ""
                    continue
                }
                val header = value.field == ConnectionLogField.TIME_APP_PROTOCOL
                val text = if (header) {
                    value.text + value.separator
                } else {
                    value.text
                }
                val separator = if (header) "" else value.separator
                part.separator.text = styledText(separator, separator.indexOf('→'))
                part.separator.setTextColor(color)
                part.separator.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
                part.field.visibility = if (value.icon == null) View.VISIBLE else View.GONE
                part.field.text = if (value.icon != null) "" else styledText(
                    text,
                    if (header && value.separator.contains('→')) value.text.length + value.separator.indexOf(
                        '→'
                    ) else -1,
                    value.boldRange
                )
                part.field.tag = if (value.icon == null) value.field else null
                part.field.setTextColor(color)
                part.field.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
                part.field.maxWidth =
                    (width - part.separator.paint.measureText(separator).toInt()).coerceAtLeast(1)
            }
            binding.fieldsFlow.referencedIds = parts
                .take(row.parts.size)
                .map { it.root.id }.toIntArray()
        }

        private fun bindIcon(part: ItemConnectionLogPartBinding, icon: ConnectionLogIcon?, size: Float, rowColor: Int) {
            val view = part.icon
            if (icon == null) {
                view.visibility = View.GONE
                view.setImageDrawable(null)
                view.imageTintList = null
                view.contentDescription = null
                view.tag = null
                return
            }
            view.visibility = View.VISIBLE
            if (view.tag != icon) {
                view.setImageResource(icon.drawable)
                view.contentDescription = icon.description
                view.tag = icon
            }
            val tint = if (icon == ConnectionLogIcon.DIRECT) {
                rowColor
            } else {
                ContextCompat.getColor(itemView.context, icon.color)
            }
            if (view.imageTintList?.defaultColor != tint) {
                view.imageTintList = ColorStateList.valueOf(tint)
            }
            val pixels = size.roundToInt().coerceAtLeast(1)
            if (view.layoutParams.width != pixels || view.layoutParams.height != pixels) {
                view.layoutParams = view.layoutParams.apply {
                    width = pixels
                    height = pixels
                }
            }
        }

        private fun styledText(
            text: String,
            arrow: Int,
            boldRange: IntRange? = null
        ): CharSequence {
            if (arrow < 0 && boldRange == null) {
                return text
            }
            return SpannableString(text).apply {
                if (arrow >= 0) {
                    setSpan(CenteredArrowSpan(), arrow, arrow + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (boldRange != null) {
                    setSpan(
                        StyleSpan(Typeface.BOLD),
                        boldRange.first,
                        boldRange.last + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
        }
    }

    private object RowsDiff : DiffUtil.ItemCallback<ConnectionLogRow>() {
        override fun areItemsTheSame(
            oldItem: ConnectionLogRow,
            newItem: ConnectionLogRow
        ): Boolean {
            val old = oldItem.record
            val new = newItem.record
            return old.time == new.time
                    && old.uid == new.uid
                    && old.source == new.source
                    && old.destination == new.destination
                    && old.port == new.port
                    && old.protocol == new.protocol
                    && (old.uid != null || old.domains.firstOrNull() == new.domains.firstOrNull())
        }

        override fun areContentsTheSame(
            oldItem: ConnectionLogRow,
            newItem: ConnectionLogRow
        ) = oldItem == newItem
    }
}
