package pan.alexander.tordnscrypt.connection_logs

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDecision
import pan.alexander.tordnscrypt.domain.connection_records.entities.RoutingDirection
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.apps.InstalledAppNamesStorage
import java.io.File
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class ConnectionLogIconsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val names = InstalledAppNamesStorage(Dispatchers.Unconfined, dagger.Lazy { error("Unexpected app discovery") }).apply {
        updateAppUidToNames(listOf(ApplicationData(name = "Test app", uid = 10123)))
    }
    private val mapper = ConnectionLogRowMapper(context, { names },
        context.getSharedPreferences("log-icons-test", Context.MODE_PRIVATE))
    private val packet = ConnectionLogRecord(System.currentTimeMillis(), listOf("example.com"),
        uid = 10123, destination = "192.0.2.1", port = 443, protocol = 6, hasDns = true)
    private val routes = mapOf(
        RoutingDirection.UNSPECIFIED to null,
        RoutingDirection.DIRECT to ConnectionLogIcon.DIRECT,
        RoutingDirection.TOR to ConnectionLogIcon.TOR,
        RoutingDirection.DNSCRYPT to ConnectionLogIcon.DNSCRYPT,
        RoutingDirection.I2P to ConnectionLogIcon.I2P,
        RoutingDirection.PROXY to ConnectionLogIcon.PROXY)
    private val decisions = mapOf(
        RoutingDecision.UNSPECIFIED to null,
        RoutingDecision.ALLOWED to null,
        RoutingDecision.BLOCKED to ConnectionLogIcon.BLOCKED,
        RoutingDecision.BLOCKED_OR_FAILED to ConnectionLogIcon.BLOCKED_OR_FAILED)

    @Test fun iconsPreserveDirectionAndDecisionPrecedence() {
        for ((direction, route) in routes) {
            for ((decision, outcome) in decisions) {
                for (blocked in listOf(false, true)) {
                    val row = mapper.map(listOf(packet.copy(direction = direction,
                        decision = decision, blocked = blocked))).single()
                    assertEquals(if (blocked || outcome != null) null else route,
                        row.parts.singleOrNull { it.field == ConnectionLogField.DIRECTION }?.icon)
                    assertEquals(outcome, row.parts.singleOrNull { it.field == ConnectionLogField.DECISION }?.icon)
                    assertEquals("", row.parts.last().separator)
                }
                val dns = mapper.map(listOf(packet.copy(uid = null, direction = direction,
                    decision = decision, blocked = outcome != null))).single()
                assertTrue(dns.parts.none { it.field == ConnectionLogField.DIRECTION })
                assertEquals(outcome, dns.parts.singleOrNull { it.field == ConnectionLogField.DECISION }?.icon)
            }
        }
    }

    private fun rowFor(icon: ConnectionLogIcon): ConnectionLogRow {
        val route = routes.entries.singleOrNull { it.value == icon }?.key ?: RoutingDirection.UNSPECIFIED
        val decision = decisions.entries.singleOrNull { it.value == icon }?.key ?: RoutingDecision.ALLOWED
        return mapper.map(listOf(packet.copy(direction = route, decision = decision,
            blocked = icon == ConnectionLogIcon.BLOCKED || icon == ConnectionLogIcon.BLOCKED_OR_FAILED))).single()
    }

    private fun themedContext(night: Boolean): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        return ContextThemeWrapper(context.createConfigurationContext(configuration), R.style.AppTheme)
    }

    private fun createHolder(context: Context): ConnectionLogsAdapter.ConnectionLogHolder {
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            layout(0, 0, 960, 1800)
        }
        return ConnectionLogsAdapter(36f).createViewHolder(list, 0) as ConnectionLogsAdapter.ConnectionLogHolder
    }

    private fun measure(holder: ConnectionLogsAdapter.ConnectionLogHolder) {
        holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        holder.itemView.layout(0, 0, 960, holder.itemView.measuredHeight)
    }

    private fun visibleFields(holder: ConnectionLogsAdapter.ConnectionLogHolder): List<TextView> {
        val root = holder.itemView as ViewGroup
        return (0 until root.childCount).mapNotNull { index ->
            (root.getChildAt(index) as? TextView)?.takeIf { it.visibility == View.VISIBLE }
        }
    }

    private fun iconSpan(holder: ConnectionLogsAdapter.ConnectionLogHolder): InlineLogIconSpan {
        val text = visibleFields(holder).last().text as android.text.Spanned
        return text.getSpans(0, text.length, InlineLogIconSpan::class.java).single()
    }

    private fun assertTint(drawable: android.graphics.drawable.Drawable, color: Int) {
        val bitmap = Bitmap.createBitmap(drawable.bounds.width(), drawable.bounds.height(), Bitmap.Config.ARGB_8888)
        try {
            drawable.draw(Canvas(bitmap))
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue("Icon must render with the expected tint", pixels.any { it == color })
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun recycledIconsKeepTheirTintLabelsAndSizeInBothThemes() {
        instrumentation.runOnMainSync {
            for (night in listOf(false, true)) {
                val themed = themedContext(night)
                val holder = createHolder(themed)
                for (icon in ConnectionLogIcon.entries) {
                    val row = rowFor(icon)
                    for (size in listOf(24f, 36f, 48f)) {
                        holder.bind(row, size)
                        measure(holder)
                        val field = visibleFields(holder).last()
                        val text = field.text as android.text.Spanned
                        val span = iconSpan(holder)
                        assertEquals(icon.label, text.subSequence(text.getSpanStart(span), text.getSpanEnd(span)).toString())
                        assertTrue(field.contentDescription.endsWith(icon.description))
                        assertTint(span.drawable, ContextCompat.getColor(themed,
                            if (icon == ConnectionLogIcon.DIRECT) row.color else icon.color))
                        assertEquals(size.roundToInt(), span.drawable.bounds.width())
                        assertEquals(size.roundToInt(), span.drawable.bounds.height())
                        val drawable = span.drawable
                        holder.bind(row, size)
                        assertSame("Unchanged icons should reuse their drawable", drawable, iconSpan(holder).drawable)
                    }
                }
                val direct = rowFor(ConnectionLogIcon.DIRECT)
                holder.bind(direct, 36f)
                val directDrawable = iconSpan(holder).drawable
                for (color in listOf(R.color.liveLogEntryDnsUsed, R.color.liveLogEntryNoDns,
                    R.color.liveLogEntryDnsUsed)) {
                    holder.bind(direct.copy(color = color), 36f)
                    assertTint(iconSpan(holder).drawable, ContextCompat.getColor(themed, color))
                    assertSame("Changing row color should retain the direct drawable",
                        directDrawable, iconSpan(holder).drawable)
                }
                holder.bind(mapper.map(listOf(packet.copy(domains = emptyList()))).single(), 36f)
                assertTrue(visibleFields(holder).all {
                    val text = it.text
                    text !is android.text.Spanned || text.getSpans(0, text.length, InlineLogIconSpan::class.java).isEmpty()
                })
                assertTrue(visibleFields(holder).all { it.contentDescription == null })

                holder.bind(rowFor(ConnectionLogIcon.TOR), 36f)
                holder.bind(mapper.map(listOf(packet.copy(domains = listOf("first.example", "second.example")))).single(), 36f)
                val field = visibleFields(holder).last()
                assertEquals("192.0.2.1:443", field.text.toString())
                assertNull(field.contentDescription)
            }
        }
    }

    @Test fun vectorsRenderDistinctSymbolsAndPreviewRowsInBothThemes() {
        instrumentation.runOnMainSync {
            for (night in listOf(false, true)) {
                val themed = themedContext(night)
                val holder = createHolder(themed)
                val signatures = HashSet<List<Int>>()
                val preview = Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(preview)
                    canvas.drawColor(ContextCompat.getColor(themed, R.color.colorPrimary))
                    var top = 20f
                    for (icon in ConnectionLogIcon.entries) {
                        holder.bind(rowFor(icon), 36f)
                        measure(holder)
                        val span = iconSpan(holder)
                        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                        try {
                            val drawable = span.drawable
                            val bounds = android.graphics.Rect(drawable.bounds)
                            drawable.setBounds(0, 0, 32, 32)
                            drawable.draw(Canvas(bitmap))
                            val pixels = IntArray(1024)
                            bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32)
                            val alpha = pixels.map { android.graphics.Color.alpha(it) }
                            assertTrue("Empty icon: $icon", alpha.any { it > 127 })
                            assertTrue("Symbols must have distinct shapes: $icon", signatures.add(alpha))
                            drawable.bounds = bounds
                        } finally {
                            bitmap.recycle()
                        }
                        canvas.save()
                        canvas.translate(20f, top)
                        holder.itemView.draw(canvas)
                        canvas.restore()
                        top += holder.itemView.height + 20f
                    }
                    File(context.cacheDir, "connection-log-icons-${if (night) "dark" else "light"}.png")
                        .outputStream().use { preview.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally {
                    preview.recycle()
                }
            }
        }
    }
}
