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
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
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
import pan.alexander.tordnscrypt.databinding.ItemModuleLogBinding
import pan.alexander.tordnscrypt.databinding.ItemConnectionLogBinding
import pan.alexander.tordnscrypt.databinding.ItemConnectionLogPartBinding
import kotlin.math.roundToInt

class ConnectionLogsAdapter(private var textSize: Float) :
    ListAdapter<ConnectionLogItem, ConnectionLogsAdapter.LogHolder>(RowsDiff) {

    fun setTextSize(size: Float) {
        if (textSize != size) {
            textSize = size
            notifyItemRangeChanged(0, itemCount, size)
        }
    }

    override fun getItemViewType(position: Int) = if (getItem(position) is DnsCryptLogRow) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LogHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 1) {
            DnsCryptLogHolder(ItemModuleLogBinding.inflate(inflater, parent, false))
        } else {
            ConnectionLogHolder(ItemConnectionLogBinding.inflate(inflater, parent, false), parent)
        }
    }

    override fun onBindViewHolder(holder: LogHolder, position: Int) {
        holder.bind(getItem(position), textSize)
    }

    abstract class LogHolder(view: View) : RecyclerView.ViewHolder(view) {
        abstract fun bind(row: ConnectionLogItem, size: Float)
    }

    class DnsCryptLogHolder(val binding: ItemModuleLogBinding) : LogHolder(binding.root) {
        override fun bind(row: ConnectionLogItem, size: Float) {
            binding.moduleLog.text = (row as DnsCryptLogRow).text
            binding.moduleLog.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        }
    }

    class ConnectionLogHolder(private val binding: ItemConnectionLogBinding, private val list: ViewGroup) :
        LogHolder(binding.root) {
        private val parts = ArrayList<ItemConnectionLogPartBinding>()
        private var cachedIcon: ConnectionLogIcon? = null
        private var cachedDrawable: Drawable? = null
        private var cachedTint: Int? = null

        override fun bind(row: ConnectionLogItem, size: Float) {
            row as ConnectionLogRow
            val icon = row.parts.lastOrNull()?.icon
            val textPartCount = if (icon == null) row.parts.size else row.parts.size - 1
            while (parts.size < textPartCount) {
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
                val value = if (index < textPartCount) row.parts[index] else null
                part.root.visibility = if (value == null) View.GONE else View.VISIBLE
                part.field.contentDescription = null
                part.field.tag = value?.field
                if (value == null) {
                    part.field.text = ""
                    continue
                }
                val separator = if (value.separator.startsWith(" →")) {
                    value.separator.replaceFirst(' ', '\u00a0')
                } else {
                    value.separator
                }
                part.field.text = styledText(
                    value.text + separator,
                    if (separator.contains('→')) value.text.length + separator.indexOf('→') else -1,
                    value.boldRange,
                    arrowPrefixStart = if (value.field == ConnectionLogField.TIME_APP_PROTOCOL
                        && value.boldRange != null) {
                        value.boldRange.last + 2
                    } else {
                        -1
                    }
                )
                part.field.setTextColor(color)
                part.field.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
                part.field.maxWidth = width
            }
            val drawable = iconDrawable(icon, size, color)
            if (icon != null && drawable != null && textPartCount > 0) {
                val field = parts[textPartCount - 1].field
                val text = field.text
                field.text = SpannableStringBuilder(text).apply {
                    val start = length
                    append(icon.label)
                    setSpan(InlineLogIconSpan(drawable), start, length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                field.contentDescription = text.toString() + icon.description
            }
            binding.fieldsFlow.referencedIds = IntArray(textPartCount) { parts[it].root.id }
        }

        private fun iconDrawable(icon: ConnectionLogIcon?, size: Float, rowColor: Int): Drawable? {
            if (icon == null) {
                cachedIcon = null
                cachedDrawable = null
                cachedTint = null
                return null
            }
            if (cachedIcon != icon) {
                cachedIcon = icon
                cachedDrawable = ContextCompat.getDrawable(itemView.context, icon.drawable)?.mutate()
                cachedTint = null
            }
            val drawable = cachedDrawable ?: return null
            val tint = if (icon == ConnectionLogIcon.DIRECT) {
                rowColor
            } else {
                ContextCompat.getColor(itemView.context, icon.color)
            }
            if (cachedTint != tint) {
                drawable.setTint(tint)
                cachedTint = tint
            }
            val pixels = size.roundToInt().coerceAtLeast(1)
            drawable.setBounds(0, 0, pixels, pixels)
            return drawable
        }

        private fun styledText(
            text: String,
            arrow: Int,
            boldRange: IntRange? = null,
            arrowPrefixStart: Int = -1
        ): CharSequence {
            if (arrow < 0 && boldRange == null) {
                return text
            }
            return SpannableString(text).apply {
                if (arrow >= 0) {
                    val start = when {
                        arrowPrefixStart in 0 until arrow -> arrowPrefixStart
                        arrow > 1 && text[arrow - 1] == '\u00a0' ->
                            Character.offsetByCodePoints(text, arrow - 1, -1)
                        else -> arrow
                    }
                    setSpan(CenteredArrowSpan(), start, arrow + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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

    private object RowsDiff : DiffUtil.ItemCallback<ConnectionLogItem>() {
        override fun areItemsTheSame(
            oldItem: ConnectionLogItem,
            newItem: ConnectionLogItem
        ): Boolean {
            if (oldItem is DnsCryptLogRow || newItem is DnsCryptLogRow) {
                return oldItem is DnsCryptLogRow && newItem is DnsCryptLogRow
            }
            oldItem as ConnectionLogRow
            newItem as ConnectionLogRow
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
            oldItem: ConnectionLogItem,
            newItem: ConnectionLogItem
        ) = oldItem == newItem
    }
}
