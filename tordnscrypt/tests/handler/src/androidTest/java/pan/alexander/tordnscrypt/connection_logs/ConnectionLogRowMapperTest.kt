package pan.alexander.tordnscrypt.connection_logs

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor
import pan.alexander.tordnscrypt.domain.connection_records.OnConnectionLogRecordsUpdatedListener
import pan.alexander.tordnscrypt.domain.connection_records.entities.*
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.apps.InstalledAppNamesStorage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ConnectionLogRowMapperTest {
    private val interactor = object : ConnectionLogRecordsInteractor {
        override fun addOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) = Unit
        override fun removeOnConnectionRecordsUpdatedListener(listener: OnConnectionLogRecordsUpdatedListener) = Unit
        override fun clearConnectionRecords() = Unit
    }
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences = context.getSharedPreferences("log-row-test", Context.MODE_PRIVATE)
    private val names = InstalledAppNamesStorage(Dispatchers.Unconfined, dagger.Lazy { error("Unexpected app discovery") }).apply {
        updateAppUidToNames(listOf(ApplicationData(name = "Test app", uid = 10123)))
    }
    private val mapper = ConnectionLogRowMapper(context, { names }, preferences)

    @Test fun unchangedPacketsRefreshWhenApplicationNamesBecomeAvailable() {
        val presenter = ConnectionLogsPresenter({ interactor }, mapper)
        val displayed = ArrayList<List<ConnectionLogRow>>()
        presenter.onResume(object : ConnectionLogsPresenter.View {
            override fun showConnectionRecords(records: List<ConnectionLogRow>, onDisplayed: () -> Unit) {
                displayed.add(records)
                onDisplayed()
            }
        })
        val packet = listOf(ConnectionLogRecord(0, emptyList(), uid = 10123, destination = "192.0.2.1"))
        presenter.onConnectionRecordsUpdated(packet)
        names.updateAppUidToNames(listOf(ApplicationData(name = "Renamed app", uid = 10123)))
        presenter.onConnectionRecordsUpdated(packet)
        presenter.onConnectionRecordsUpdated(packet)
        assertEquals(2, displayed.size)
        val header = displayed.last().single().parts.single { it.field == ConnectionLogField.TIME_APP_PROTOCOL }
        assertEquals("Renamed app", header.text.substring(header.boldRange!!))
        presenter.onPause()
    }

    @Test fun mappingDoesNotBlockPauseOrReachAResumedView() {
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val delayed = ConnectionLogRowMapper(context, {
            entered.countDown()
            check(proceed.await(5, TimeUnit.SECONDS))
            names
        }, preferences)
        val presenter = ConnectionLogsPresenter({ interactor }, delayed)
        var displays = 0
        val view = object : ConnectionLogsPresenter.View {
            override fun showConnectionRecords(records: List<ConnectionLogRow>, onDisplayed: () -> Unit) {
                displays++
            }
        }
        presenter.onResume(view)
        val failure = AtomicReference<Throwable>()
        val worker = Thread {
            try {
                presenter.onConnectionRecordsUpdated(listOf(ConnectionLogRecord(0, emptyList(), uid = 10123)))
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        try {
            worker.start()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            presenter.onPause()
            presenter.onResume(view)
        } finally {
            proceed.countDown()
            worker.join(5000)
            presenter.onPause()
        }
        assertFalse(worker.isAlive)
        assertNull(failure.get())
        assertEquals(0, displays)
    }

    @Test fun fieldsPreserveLegacyFormattingForAllRoutesAndOutcomes() {
        val dns = DnsLogEntry(mutableListOf("example.com", "cdn.example.com"), mutableSetOf("192.0.2.1"))
        val entries = mutableListOf<ConnectionLogEntry>(dns)
        for (route in RoutingDirection.entries) {
            entries.add(PacketLogEntry(10123, "10.1.10.1", "2001:db8::1", 443, 6,
                dnsLogEntry = dns, direction = route, decision = RoutingDecision.ALLOWED))
        }
        for (decision in RoutingDecision.entries) {
            entries.add(PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 53, 17,
                direction = RoutingDirection.DNSCRYPT, decision = decision).apply {
                blocked = decision == RoutingDecision.BLOCKED || decision == RoutingDecision.BLOCKED_OR_FAILED
            })
        }
        entries.add(PacketLogEntry(-1, "10.1.10.1", "192.0.2.1", 0, 1, reverseDns = "reverse.example"))
        entries.add(dns.copy(blockedByIpv6 = true, decision = RoutingDecision.BLOCKED_OR_FAILED).apply { blocked = true })
        ConnectionLogModuleStates().use {
            for (entry in entries) {
                entry.time = System.currentTimeMillis()
                val row = mapper.map(ConnectionLogRecord.snapshot(listOf(entry))).single()
                val expected = when (entry) {
                    is DnsLogEntry -> if (entry.blocked) {
                        "example.com → cdn.example.com ipv6 → blocked/failed"
                    } else {
                        "example.com → cdn.example.com"
                    }
                    is PacketLogEntry -> if (entry.uid == -1) {
                        "reverse.example → 192.0.2.1"
                    } else if (entry.dnsLogEntry != null) {
                        "example.com → cdn.example.com → 2001:db8::1:443" + when (entry.direction) {
                            RoutingDirection.UNSPECIFIED -> ""
                            RoutingDirection.DIRECT -> " → direct"
                            RoutingDirection.TOR -> " → tor"
                            RoutingDirection.PROXY -> " → proxy"
                            RoutingDirection.DNSCRYPT -> " → dnscrypt"
                            RoutingDirection.I2P -> " → i2p"
                        }
                    } else {
                        "192.0.2.1:53" + when (entry.decision) {
                            RoutingDecision.UNSPECIFIED, RoutingDecision.ALLOWED -> " → dnscrypt"
                            RoutingDecision.BLOCKED -> " → blocked"
                            RoutingDecision.BLOCKED_OR_FAILED -> " → blocked/failed"
                        }
                    }
                }
                val output = row.parts.joinToString("") { it.text + it.separator }
                assertEquals(expected, if (entry is PacketLogEntry) {
                    output.substringAfter(") → ")
                } else {
                    output.substringAfter("] ")
                })
                assertEquals("", row.parts.last().separator)
                if (entry is PacketLogEntry && entry.dnsLogEntry != null) {
                    assertEquals(listOf("example.com", "cdn.example.com"),
                        row.parts.filter { it.field == ConnectionLogField.HOSTNAME }.map { it.text })
                }
            }
        }
    }

    @Test fun snapshotsDetachAliasesAndIncludeInheritedState() {
        val dns = DnsLogEntry(mutableListOf("example.com"), mutableSetOf("192.0.2.1"))
        val packet = PacketLogEntry(10123, "10.1.10.1", "192.0.2.1", 443, 6, dnsLogEntry = dns)
            .apply { time = 123L; blocked = true }
        val snapshot = ConnectionLogRecord.snapshot(listOf(packet)).single()
        dns.domainsChain.add("later.example")
        packet.time = 456L
        packet.blocked = false
        assertEquals(listOf("example.com"), snapshot.domains)
        assertEquals(123L, snapshot.time)
        assertTrue(snapshot.blocked)
        val entries = (0..210).map { index ->
            dns.copy(visible = index != 210).apply { time = index.toLong() }
        }
        val records = ConnectionLogRecord.snapshot(entries)
        assertEquals(199, records.size)
        assertEquals(11L, records.first().time)
        assertEquals(209L, records.last().time)
    }

    @Test fun recycledFieldsDropOldRoutesAndWrapLongAddresses() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val list = RecyclerView(context)
            list.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
            list.layout(0, 0, 420, 800)
            val adapter = ConnectionLogsAdapter(28f)
            val holder = adapter.createViewHolder(list, 0)
            val packet = ConnectionLogRecord(System.currentTimeMillis(), listOf("long-" + "x".repeat(80) + ".example"),
                uid = 10123, destination = "2001:db8:1234:5678:abcd:abcd:abcd:abcd", port = 443,
                protocol = 6, hasDns = true, direction = RoutingDirection.TOR)
            val first = mapper.map(listOf(packet)).single()
            holder.bind(first, 28f)
            holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            holder.itemView.layout(0, 0, 420, holder.itemView.measuredHeight)
            val root = holder.itemView as android.view.ViewGroup
            assertTrue(root.height > 56)
            val header = (0 until root.childCount).mapNotNull { index ->
                root.getChildAt(index) as? TextView
            }.single { it.tag == ConnectionLogField.TIME_APP_PROTOCOL }
            assertTrue(header.text.toString().replace('\u00a0', ' ').endsWith(" Test app (TCP) → "))
            assertEquals("The timestamp, app and protocol should fit on one line", 1, header.lineCount)
            val headerText = header.text as android.text.Spanned
            val bold = headerText.getSpans(0, headerText.length, android.text.style.StyleSpan::class.java).single()
            assertEquals("Test app", headerText.subSequence(headerText.getSpanStart(bold), headerText.getSpanEnd(bold)).toString())
            for (index in 0 until root.childCount) {
                val child = root.getChildAt(index)
                if (child.visibility == View.VISIBLE) {
                    assertTrue("Field exceeds the row width", child.right <= root.width)
                    if (child is TextView) {
                        val field = child
                        val value = first.parts.single { it.field == field.tag }
                        assertEquals(value.text + value.separator, field.text.toString().removeSuffix("tor").replace('\u00a0', ' '))
                    }
                }
            }
            holder.bind(mapper.map(listOf(packet.copy(domains = emptyList(),
                direction = RoutingDirection.UNSPECIFIED, blocked = true,
                decision = RoutingDecision.BLOCKED))).single(), 32f)
            val fields = (0 until root.childCount).mapNotNull { index ->
                (root.getChildAt(index) as? TextView)?.takeIf { it.visibility == View.VISIBLE }
            }
            assertTrue(fields.none { it.tag == ConnectionLogField.DIRECTION || it.tag == ConnectionLogField.HOSTNAME })
            val finalField = fields.last()
            val text = finalField.text as android.text.Spanned
            val span = text.getSpans(0, text.length, InlineLogIconSpan::class.java).single()
            assertEquals("blocked", text.subSequence(text.getSpanStart(span), text.getSpanEnd(span)).toString())
            assertTrue(finalField.contentDescription.endsWith("Blocked"))
            assertTrue(fields.all { it.textSize == 32f && it.currentTextColor == context.getColor(R.color.liveLogEntryBlocked) })
        }
    }

    @Test fun wrappedHostnamesAndIpv6AddressesKeepArrowsOnTheirFinalLine() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val packet = ConnectionLogRecord(System.currentTimeMillis(),
                listOf("a53a9a7f069fd1b6c.dualstack.awsglobalaccelerator.com"), uid = 10123,
                destination = "2600:9000:a61f:527c:8e4a:4b48:bbfd:c9bb", port = 443,
                protocol = ConnectionProtocol.TCP, direction = RoutingDirection.TOR)
            val row = mapper.map(listOf(packet)).single()
            for (width in listOf(240, 420)) {
                val list = RecyclerView(context).apply {
                    layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
                    layout(0, 0, width, 800)
                }
                val holder = ConnectionLogsAdapter(28f).createViewHolder(list, 0)
                for (size in listOf(20f, 28f, 42f)) {
                    holder.bind(row, size)
                    holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    holder.itemView.layout(0, 0, width, holder.itemView.measuredHeight)
                    val root = holder.itemView as android.view.ViewGroup
                    for (index in 0 until root.childCount) {
                        val field = root.getChildAt(index) as? TextView ?: continue
                        if (field.tag != ConnectionLogField.HOSTNAME && field.tag != ConnectionLogField.DESTINATION_PORT) {
                            continue
                        }
                        val value = row.parts.single { it.field == field.tag }
                        assertEquals(value.text + value.separator, field.text.toString().removeSuffix("tor").replace('\u00a0', ' '))
                        val arrow = field.text.indexOf('→')
                        assertTrue(arrow >= 0)
                        assertEquals("Arrow must remain on the final line for ${field.tag} at $width px / $size px",
                            field.lineCount - 1, field.layout.getLineForOffset(arrow))
                        assertEquals("Arrow must share the final content line at $width px / $size px",
                            field.layout.getLineForOffset(value.text.lastIndex),
                            field.layout.getLineForOffset(arrow))
                        if (field.tag == ConnectionLogField.DESTINATION_PORT) {
                            val spans = field.text as android.text.Spanned
                            val icon = spans.getSpans(0, spans.length, InlineLogIconSpan::class.java).single()
                            val iconStart = spans.getSpanStart(icon)
                            assertEquals("Route icon must follow the arrow on the final line",
                                field.layout.getLineForOffset(arrow), field.layout.getLineForOffset(iconStart))
                        }
                        assertTrue(field.right <= width)
                        if (width == 240) {
                            assertTrue("Expected a wrapped field at $width px / $size px", field.lineCount > 1)
                        }
                    }
                }
            }
        }
    }

    @Test fun sharedUidHeaderKeepsItsArrowAfterAllApplicationNames() {
        val sharedApps = ApplicationData(name = "Application one", uid = 10124).apply {
            addName("Application two")
            addName("Application three")
        }
        names.updateAppUidToNames(listOf(sharedApps))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val list = RecyclerView(context).apply {
                layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
                layout(0, 0, 420, 800)
            }
            val holder = ConnectionLogsAdapter(28f).createViewHolder(list, 0)
            val row = mapper.map(listOf(ConnectionLogRecord(System.currentTimeMillis(),
                listOf("example.com"), uid = 10124, destination = "192.0.2.1", port = 443,
                protocol = ConnectionProtocol.TCP))).single()
            holder.bind(row, 28f)
            holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            holder.itemView.layout(0, 0, 420, holder.itemView.measuredHeight)
            val root = holder.itemView as android.view.ViewGroup
            val header = (0 until root.childCount).mapNotNull { index ->
                root.getChildAt(index) as? TextView
            }.single { it.tag == ConnectionLogField.TIME_APP_PROTOCOL }
            assertTrue(header.lineCount > 1)
            assertTrue(header.text.toString().replace('\u00a0', ' ').endsWith("${sharedApps.names.joinToString(", ")} (TCP) → "))
            assertEquals(1, header.text.count { it == '→' })
        }
    }

    @Test fun wrappedHeadersKeepTheWholeProtocolWithTheirArrow() {
        names.updateAppUidToNames(listOf(ApplicationData(name = "Google Calendar Sync", uid = 10125)))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (width in listOf(240, 420, 637)) {
                val list = RecyclerView(context).apply {
                    layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
                    layout(0, 0, width, 800)
                }
                val holder = ConnectionLogsAdapter(36f).createViewHolder(list, 0)
                for (protocol in listOf(ConnectionProtocol.TCP, ConnectionProtocol.UDP)) {
                    val row = mapper.map(listOf(ConnectionLogRecord(System.currentTimeMillis(),
                        emptyList(), uid = 10125, destination = "9.9.9.9", port = 53,
                        protocol = protocol))).single()
                    for (size in listOf(20f, 28f, 36f, 42f)) {
                        holder.bind(row, size)
                        holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                        holder.itemView.layout(0, 0, width, holder.itemView.measuredHeight)
                        val header = holder.itemView.findViewWithTag<TextView>(ConnectionLogField.TIME_APP_PROTOCOL)
                        val text = header.text.toString()
                        val protocolStart = text.lastIndexOf('(')
                        val arrow = text.indexOf('→')
                        assertTrue(protocolStart >= 0 && arrow > protocolStart)
                        val line = header.layout.getLineForOffset(arrow)
                        for (offset in protocolStart..arrow) {
                            assertEquals("Protocol and arrow split at $width px / $size px: $text",
                                line, header.layout.getLineForOffset(offset))
                        }
                    }
                }
            }
        }
    }

    @Test fun renderedArrowsAlignWithTextBodyCenters() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val list = RecyclerView(context).apply {
                layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context)
                layout(0, 0, 420, 800)
            }
            val holder = ConnectionLogsAdapter(28f).createViewHolder(list, 0)
            val row = mapper.map(listOf(ConnectionLogRecord(System.currentTimeMillis(),
                listOf("example.com"), uid = 10123, destination = "192.0.2.1", port = 443,
                protocol = ConnectionProtocol.TCP))).single()
            for (size in listOf(20f, 28f, 42f)) {
                holder.bind(row, size)
                val root = holder.itemView as android.view.ViewGroup
                val header = root.getChildAt(1) as TextView
                val hostname = root.getChildAt(2) as TextView
                for (view in listOf(header, hostname)) {
                    val text = view.text as android.text.Spanned
                    val span = text.getSpans(0, text.length, android.text.style.ReplacementSpan::class.java).single()
                    val spanWidth = kotlin.math.ceil(view.paint.measureText(text,
                        text.getSpanStart(span), text.getSpanEnd(span))).toInt()
                    val bitmap = android.graphics.Bitmap.createBitmap(spanWidth + 110, 120, android.graphics.Bitmap.Config.ARGB_8888)
                    try {
                        val canvas = android.graphics.Canvas(bitmap)
                        val paint = android.graphics.Paint(view.paint).apply { color = android.graphics.Color.BLACK }
                        canvas.drawText("x", 10f, 80f, paint)
                        val arrow = text.indexOf('→')
                        val arrowX = 90f + paint.measureText(text, text.getSpanStart(span), arrow)
                        span.draw(canvas, text, text.getSpanStart(span), text.getSpanEnd(span), 90f, 0, 80, 120, paint)
                        fun inkCenter(left: Int, right: Int): Float {
                            var first = bitmap.height
                            var last = -1
                            for (y in 0 until bitmap.height) {
                                for (x in left until right) {
                                    if (android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 127) {
                                        first = minOf(first, y)
                                        last = maxOf(last, y)
                                    }
                                }
                            }
                            assertTrue("Expected rendered ink", last >= first)
                            return (first + last) / 2f
                        }
                        assertEquals("Arrow ink should align with the lowercase text body at $size px",
                            inkCenter(0, 70), inkCenter(kotlin.math.ceil(arrowX).toInt(), bitmap.width), 1f)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
    }
}
