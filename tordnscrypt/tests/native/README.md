Portrait navigation always includes MAIN, LOG and the three module tabs. MAIN is
first. LOG is second when connection logging is enabled and DNSCrypt, Tor or the
firewall is active; otherwise LOG is last. Module tabs use running-first order,
with TOR, DNS, I2P as their base order. Tab identities and the selected page survive
reordering, logging setting changes and activity recreation. The Material tab bar
always uses automatic width/scroll behavior. Tests cover all running/stopped module
and firewall combinations with logging enabled/disabled, selection retention, and
narrow/wide layouts in both reading directions. Portrait layout fixtures use
portrait resources, matching the tab bar.
Disabled LOG shows the idle text without an animation or connection-record
subscription. Changing the setting while LOG is visible clears retained text and
attaches/detaches its listener; late disabled callbacks cannot restore records.
Tabs refresh on activity startup and connection-log setting changes; status
broadcasts do not rebuild the tab list. Firewall status still updates its menu
and the main Start/Stop button. The activity regression observes adapter changes
to check that status broadcasts leave the tab list untouched.
Landscape keeps its original dashboard and combined DNSCrypt
and connection-log display. In portrait, DNS shows only DNSCrypt output; LOG owns
the connection-record listener only while resumed. Retained DNSCrypt log callbacks
preserve the portrait version label after
DNSCrypt stops, including while Tor or the firewall keeps the parser running;
the presenter regression also checks that DNS output stays separate from connection records.
The portrait DNS presenter follows Tor's existing stopped-state lifecycle: startup
and version-result updates restore the version label, while stopped DNSCrypt log
callbacks leave it untouched. There is no separate fragment initialization or
view-ready notification. Like Tor, its cached module state starts as STOPPED.
Portrait startup posts only the default text render until the current UI creation
finishes, so the DNS page exists even when created after MAIN. The posted render
checks presenter lifetime, current state and the saved running flag; it neither
reports a module stop nor changes recovery preferences. Controlled startup tests
cover late view readiness, starting before rendering, presenter shutdown and
preservation of the saved recovery flag. Version-result
updates in portrait no longer depend on Tor/firewall state. Lifecycle coverage
closes and relaunches the activity with DNSCrypt stopped and Tor/I2P running, then
recreates it; alignment checks use the naturally initialized DNS label.
Display-only lifecycle/animation fixtures launch in proxy mode and restore the
previous mode afterward. Mixed-log fixtures use a controlled firewall state with
TTL fixing disabled; they do not start modules or request a VPN connection.
Activity fixtures accept the agreement through its app preference before launch
and restore the previous value afterward, avoiding manual dialog interaction.
Portrait LOG uses a RecyclerView with a combined timestamp/app/protocol header
(preserving the bold app name) and separate selectable fields for each hostname,
and destination, with inline route or outcome icons.
Portrait direction and blocked/failed words are rendered as static vector icons;
their labels remain available to accessibility services. Icons follow the current
log text size, retain dedicated light/dark colors, and reuse their drawables.
The direct-route icon follows the row color, including when its holder is reused.
Blocked rows still omit direction, and domain-only rows never gain a direction.
`ConnectionLogIconsTest` covers all enum combinations, theme tints, accessibility,
zoom sizing, drawable reuse, icon/text recycling and distinct vector rendering.
It writes synthetic light/dark row previews into the test app's cache directory.
Text-field arrows stay inline after their content, including multiline shared-UID
app names, hostnames and IPv6 destinations. Arrows follow the final wrapped line
in narrow landscape columns instead of centering beside the entire text block.
The final Unicode code point, nonbreaking space and arrow share one replacement
span, keeping the arrow with the final content line even during emergency wrapping.
App headers keep the entire parenthesized protocol and arrow together; narrow-width
regressions cover TCP and UDP headers across several text sizes.
Log fields use simple line breaking to fill narrow columns without paragraph
balancing. Route and decision icons follow inline in the final text field, retaining
their labels for selection and accessibility. Each field uses a TextView root without
a wrapper layout; holders cache the inline icon drawable directly. Narrow-width regressions cover
wrapped fields at several log text sizes.
Arrow spans center the visible glyph against lowercase text-body ink rather than the
font baseline; raster regressions cover inline and standalone arrows at multiple sizes.
Both orientations receive detached snapshots from the existing converter and use
the same connection-row adapter and existing 200-record window. The obsolete HTML
connection formatter and listener API have been removed; module-log HTML formatting
remains independent. History clearing uses the structured-record interactor. Landscape combines
structured connection rows and a DNSCrypt text-row type in that single adapter. DNSCrypt output retains its spans and appears above connection rows;
the version appears when stopped with no visible connection records. There is no
landscape dots animation or LOG explanation text. The DNS presenter creates its
zoom detector only in portrait; landscape gestures belong to `CombinedLogsView`.
`CombinedLogsViewTest` covers
mixed rows, spans, scaling, overlapping updates, paused scrolling, disabled logging,
rotation and subscription cleanup.
The landscape list is a single D-pad focus target with a focus frame, like the Tor
and I2P logs. Landscape module text and connection fields are not selectable;
portrait fields retain selection. Up/Down scroll the focused panel by half a page,
and Up at the beginning returns focus to Start. Touch scrolling does not show the
focus frame. `LandscapeLogDpadTest` exercises actual key events for module output
and mixed connection rows, including pausing and resuming live following.
Its narrow-column hostname fixture saves
`landscape-inline-arrows.png` in the test app cache for visual inspection when
the device supports instrumentation screenshots.
Both log views preserve a surviving visible row while a list diff is laid out, then
smoothly follow the new tail.
The final easing step lasts at least 250 ms, matching the module tabs' usual
scroll duration; frame probes also check that short updates do not finish abruptly.
Initial population and updates without a surviving
visible anchor snap into place without scrolling through old history.
Returning to portrait LOG explicitly treats the first snapshot after the wave as
initial population, even if RecyclerView retains old child views. Focus restoration
is skipped for that layout so an old selectable field cannot scroll it away again.
The first visible frame is checked at the bottom without animation after leaving from the tail or
while reading older records.
Following stays active until
scrolling becomes idle and stops when the user drags or the view pauses. Frame
probes cover appending while evicting the oldest record from a full list in both
orientations, checking forward animation without a backward frame or scroll.
`LogTailScrollerTest` also exercises the shared scroller in narrow and wide
viewports without depending on module state or device rotation support.
DNS output regressions also cover changed
lines of the same length without repeating unchanged renders.
The DNS presenter only subscribes to DNSCrypt output; connection display uses the
same lifecycle-aware presenter as portrait LOG. The row mapper preserves
legacy formatting, colors, DNS-only entries, route suppression for blocked records
and tethering labels. `ConnectionLogRowMapperTest` covers expected formatting,
snapshot detachment, bounded history, the combined header and app-name emphasis,
recycled fields and long-address wrapping.
Arrow separators use nonbreaking spacing on both sides so an inline route icon
stays with the arrow on narrow rows, including older Android text layouts.
It also covers late app-name updates and cancellation while row mapping is running.
Switching tabs does not clear source history, add a polling loop or create another
record converter. Scroll-to-pause and shared text-size zoom are preserved. `ViewPagerAdapterTest`,
`MainTabsTest`, `ConnectionLogsPresenterTest` and `DnsLogPlacementTest` cover ordering,
settings changes, restoration, orientation, listener ownership, late callbacks,
duplicate updates and paused scrolling, including updates queued before the user
scrolls into the middle and pauses between text rendering and the posted scroll.
LOG preserves the original DNS behavior: auto-scroll remains enabled at the top
or bottom, updates scroll to the latest line without changing focus, and scrolling
into the middle pauses updates. Live list updates use immediate bottom positioning
and no item animations. Tests exercise scrolling around asynchronous list commits.
Paused snapshots remain eligible for display when scrolling resumes. Real-time LOG display uses the existing
log-reader cadence rather than requesting an immediate additional conversion.
Attaching the LOG listener retains the existing behavior of requesting the fast
parser cadence. Identical presentation rows are deduplicated; skipped queued snapshots can be retried after scrolling
resumes, and stale display acknowledgements cannot update a replacement view.
Pausing scrolling also invalidates queued list diffs and scroll callbacks, even if
scrolling resumes before those callbacks run. The activity regression verifies
that these callbacks cannot replace the text retained in the rendered cache.
Empty LOG displays the shared dots wave while connection logging is active,
centered in its existing text view at
1.5 times the log text size. Records retain their normal text size when they arrive.
Animation callbacks run only while the tab is resumed and empty, and are removed
when records arrive, the tab pauses, or its view is destroyed. The normal log
alignment and scrolling return when records arrive. `ConnectionLogsEmptyStateTest`
covers centering, animation progress, tab visibility and replacement by records.
Pausing LOG replaces rendered records with its empty state before returning to
the tab, and its text is excluded from saved view state. Background/resume,
tab-switch regressions and disabled view-state saving prevent old records from flashing
before the wave and a fresh snapshot. The record history itself is retained.
Short logs align at the bottom of the viewport, while empty states remain centered;
overflowing logs retain normal scrolling.
LOG uses the same outer container and card margin as DNS so their empty-state
centers align.
The LOG view binding is released after its animation callbacks and view listeners
are removed in `onDestroyView`; lifecycle and recreation regressions cover reuse.
`DotsWaveTest` verifies the reusable frames shared with excluded-site resolution.
Empty record snapshots clear previously displayed text, including while scrolling
is paused. In proxy mode, or when DNSCrypt, Tor and the firewall are all stopped or stopping, LOG
shows centered idle text at the normal log/version size
instead of animating. Proxy mode also keeps LOG last and suppresses retained
records without reading the repository; regressions cover these mode-specific rules.
Complete first-launch setup and accept the agreement in the dedicated test app
before running the activity tests.
Starting a relevant module outside proxy mode restores the wave even if the
record snapshot remains empty. Animation-driven idle transitions synchronize the presenter's state,
so a stop/restart between parser updates cannot leave the idle message stuck;
regressions omit the stopped-state records callback to exercise this sequence.
The shared record interactor hides retained
history when DNSCrypt, Tor and the firewall are all stopped or stopping, matching
the former combined display guard; I2P alone does not enable connection logs.
`ConnectionRecordsInteractorTest` covers empty notifications, module-state gating
without reading retained records, history clearing without detaching structured listeners,
and preservation of the display on read failure.

`ConnectionRecordsGetterTest` exercises VPN binding with a controlled Android
context and local VPN binders, without starting a tunnel. It covers failed and
throwing binds, retry on the next read, pending-bind deduplication, reconnects,
cleanup during a bind, stale callbacks, and registration balance. Dead/null
binding tests run only on Android versions that provide those callbacks.
On Android 6–7, a disconnect releases the old registration so the next read can
bind again; those versions cannot report a dead binding separately. A test-only
service exercises real framework stop/restart callbacks and record recovery on
these versions. Its temporary activity and service are cleaned up even when setup
or assertions fail. Android 8+ retains automatic reconnection for ordinary disconnects.
The getter preserves `BIND_IMPORTANT` without `BIND_AUTO_CREATE`: reading logs
does not start the VPN service or add a retry timer.

Internet sharing uses platform-independent domain models, a repository contract
and an interactor for hotspot-first address selection. The data repository combines
discovery and hotspot-control ports; Android broadcasts, network/interface APIs,
compatibility handling and hotspot reservations stay in `utils/ap`. Consumers
receive immutable routing snapshots instead of retaining mutable discovery helpers.
The shared platform observation retains one set of registrations without polling.
Confirmed tethered interfaces also supply actual IPv4 addresses and prefixes for
root-firewall DNS reply exceptions. Legacy active-interface broadcasts and API 36
typed callbacks identify downstreams; an Ethernet upstream or guessed subnet is
not sufficient. Stopping the hotspot retains independently active USB tethering.
`IptablesFirewallTetheringTest` covers the existing DNS UID exception and scoped
TCP/UDP source-port-53 replies, restricted to established connections, the actual
downstream source address, destination subnet and output interface. These rules
precede LAN/app filtering and disappear on the next rebuild after tethering stops.
The optional `expectedHotspotAddress` and `expectedUpstreamInterface` arguments
check live discovery and report the scoped rules for a separate root integration
check. TTL fixing is not required; DNSCrypt interception remains unchanged.
`InternetSharingInteractorTest` covers address priority without a guessed fallback,
active hotspots without IPv4, listener identity, independent routing snapshots,
USB metadata reset and hotspot-request acceptance without assuming completion.
`AndroidInternetSharingDataSourceTest` covers both legacy
tethering broadcast formats, typed hotspot interfaces, stale-state removal,
actual IPv4 subnet prefixes, translated sharing summaries and shared observation
cleanup, including callbacks arriving after observation ends. A device check
verifies that discovered addresses belong to the reported physical interfaces.
On API 36+, observation also requires a real public tethering callback before cleanup.
Local-only hotspot evidence is retained separately from the modern tethered-interface
list; regressions cover both event orders, combined interfaces, shutdown and reset.
Pass `-e expectedWifiAddress <device-wifi-ip>` to compare Wi-Fi discovery against
an independently observed device address while a VPN is running.
Pass `-e expectedEthernetAddress <device-ethernet-ip>` to check both snapshot and
observed Ethernet discovery, and `-e expectedSharingAddress <selected-ip>` to check
the selected address with or without active observation.
With hotspot enabled, pass `-e expectedHotspotAddress <hotspot-ip>` to verify its
discovery through active observation and its priority over the Wi-Fi address.
The platform source uses public tethering callbacks on API 36+, legacy system broadcasts
on older releases and physical Wi-Fi/Ethernet link information. Unknown hotspot interfaces
are not guessed from address ranges. The Tor/I2P summary keeps its existing text,
uses hotspot IPv4, then Wi-Fi IPv4, then Ethernet IPv4, and displays `10.1.10.1`
when none is known. Wi-Fi and Ethernet share one network callback; no polling is added.
That display fallback is never used as evidence for tethering routing rules.
Station Wi-Fi discovery excludes Android's `LOCAL_NETWORK` links on API 35+,
including hotspot networks exposed with the Wi-Fi transport. Snapshots and live
capability callbacks share this classification; ordinary Wi-Fi without Internet
remains eligible. `LocalNetworkLinksTest` covers both event orders, Wi-Fi/Ethernet classification,
changes without new link properties, unchanged-capability notification suppression,
network loss and cleanup. Cold hotspot discovery continues to use tethering
evidence, without discarding it merely because Android exposes the hotspot as Wi-Fi.
Real proxy access from a second Wi-Fi/hotspot client is a separate integration check.
`HotspotMenuTest` checks that menu preparation applies hotspot visibility only once,
including unknown, active and disabled states, root availability and VPN/proxy modes.
It also checks the active/disabled icon choice without launching modules or services.
Visual confirmation of the reported toolbar overlap requires the affected device.
`ModulesReceiverSharingTest` checks that changes to confirmed downstream interfaces,
IPv4 addresses or prefixes refresh root routing and DNS reply rules even while
tethering stays on. Unchanged interface sets do not request another update, and
cancellation cannot publish a false hotspot-off state.
Unregistration cancels delayed checks and rejects late callbacks and discovery
results, including after observation restarts; a fresh check can still update rules.
Sharing cleanup also precedes other receiver cleanup, so failed network-callback
unregistration cannot retain a sharing observer or allow a delayed rule update.
USB regressions cover array and legacy list broadcasts, start/stop rule-update
requests, address changes without toggling tethering, snapshot reset after
observation restarts and hotspot callbacks retaining the current USB interface metadata.
`TetheringDiscoveryTest` passes confirmed hotspot broadcasts and real interface
addresses through the platform source, data repository, domain interactor and root command generator.
It checks Tor/I2P redirects, local-subnet exemptions, DHCP/DNS forwarding, TTL
policy routing and hotspot shutdown without executing firewall commands. It
restores module state and static tethering data after each test. The optional
`expectedHotspotAddress` argument also checks actual device hotspot discovery
through root rule generation; without it, that live-state test is skipped.
Simulated hotspot interfaces do not also act as Ethernet in the fixture;
separate Ethernet Tor/I2P rules remain present after hotspot shutdown.
USB rule coverage checks Tor/I2P redirects and TTL routing with hotspot both on
and off. With USB tethering enabled, pass `-e expectedUsbInterface <usb-interface>`
and `-e expectedUsbAddress <device-usb-ip>` to exercise real USB discovery through
root rule generation and explicit-stop cleanup. This only changes test-process
metadata; it does not disable USB tethering or execute firewall commands. Without
these arguments, the live USB test is skipped. Client forwarding remains a
separate network integration check.
Hotspot TTL setup clears all selectors and routes in the app's dedicated table
63 before adding the current subnet. Cleanup is retained when the hotspot stops,
TTL fixing is disabled or root rules are cleared, so it also handles stale rules
from a previous process. Regression coverage checks ordering across subnet and
interface changes and cleanup after shutdown.
`HotspotSubnetTest` checks VPN policy classification and connection-log labels
using CIDR membership for `/23`, `/28`, `/32` and ordinary `/24` networks, including
out-of-range addresses, IPv6 and disabled hotspot/TTL states.

`ShellRuntimeTest` and `ShellLifecycleTest` exercise the app-used vendored
`android-shell` paths using real non-root shells: output, stderr, nonzero exits,
subsequent commands, streaming, console closure/reopening, shell death, queued
failures, failed writes, timeout without a Handler, rejected callback posts,
cancellation and failed initialization. Tests check process/reader/callback-thread
cleanup and watchdog reuse without idle polling. ARP regressions inject close
failures through a test-only console subclass. No root or network access is requested.
Graceful shell closure waits for the existing lifecycle notification with a
one-second deadline rather than polling. A blocking exit-trap regression verifies
that the deadline still forces termination and releases the readers.
`CommandExecutorTest` verifies that ARP reacquires a closed shared console after
another consumer closes it or a command times out, and retains a healthy console's
shell state. It uses real non-root shells in the shared-console cache, restores
the previous cache entry and checks process/reader/callback-thread cleanup.
`ShellOutputLimitTest` covers the shared stdout/stderr character and line limits,
empty-line floods, oversized unterminated lines, exact boundaries and budget reset.
Overflow must report `OUTPUT_LIMIT_EXCEEDED` with empty output, close the console,
complete queued commands once and release processes, readers and callback threads.
A stalled Handler regression checks that stderr is bounded before callbacks run.
Streaming remains exempt from aggregate limits; reader regressions preserve
Unicode, CR/LF/CRLF separators and a final line without a newline.
Streaming line listeners without a Handler run directly on the output reader,
avoiding a Runnable allocation per line; tests verify delivery on that reader
without callback accounting, a result buffer or a watchdog.
Console stderr delivery, cancellation and result finalization share the completion
lock. A blocked-append regression checks that cancellation preserves interruption,
waits for an active append, and returns a detached buffer that queued callbacks
cannot modify.
Output uses plain ArrayLists protected by the shell lifecycle monitor (stdout)
and the console completion monitor (stderr); completed lists are detached before
being handed to callers.
Watchdog regressions fill a real shell input pipe and verify timeout recovery,
one terminal callback, and process/reader cleanup. A deliberately replayed deadline
from a completed command must leave the next command running.
Command blocks use UUID-only completion markers and are parsed as brace groups
before execution. Both marker commands and the closing brace are encoded and
written together, preserving their order and final exit status. Regressions cover a
foreground child retaining stdin during a large submission, writer and timeout
completion before that child exits, successful large blocks, persistent assignments
and working directories, here-documents and final exit status.
The fixture explicitly terminates the child before checking process/reader balance;
Java process destruction does not guarantee termination of descendants.
Unused upstream APIs are removed rather than maintained; the separate libsuperuser
library and its callers remain unchanged for device compatibility.

`ShellRootRuntimeTest` runs only with the instrumentation argument
`-e shellRootTests true` and verifies UID 0 from the app's own SU console.
It covers persistent state, stderr, nonzero exits, large command blocks, timeout
recovery while a child retains stdin, interruption, streaming without a watchdog,
and process/reader/callback-thread cleanup. A separate root console terminates
only the fixture's processes after timeout or cancellation. Root access must be
granted to the test app; live NFLOG capture remains a separate integration check.

`NflogShellShutdownTest` uses real non-root shell processes and a virtual clock to
check the ten-second cleanup deadline, cancellation (including a parent timeout),
graceful closure and failures during stopping or closing. NFLOG shutdown releases
its shell in `finally`, force-terminates it when needed and atomically clears only
the reference it owns. Regressions also cover failure of the initial stop attempt
and a replacement shell published during cleanup. These tests do not start NFLOG
capture, change firewall rules or request root.

The app uses built-in Kotlin with the Kotlin version pinned in the root build.
Both Java and Kotlin instrumentation sources are explicitly registered from
`tests/handler/src/androidTest/java`. `DnsRulesProgressParcelTest` checks parcel
round trips for all download/update progress variants, including nullable URLs
and sizes above the 32-bit range. Filepicker and native tests disable Kotlin
because they contain only Java sources.

`DnsRecordLocaleTest` verifies locale-independent DNS connection-record names under
a Turkish default locale, preserving trimming, punycode decoding and null handling.
The test restores the default locale and does not start a VPN or send DNS requests.

CAPTCHA decoding reads image bounds before allocating pixels and uses power-of-two
sampling to keep both dimensions at or below 1024 pixels. Smaller CAPTCHAs retain
their original resolution; decoded ARGB pixel storage is at most 4 MiB. Notification
warnings use their existing small vector icons without attempting bitmap decoding
of vector XML resources. `TorProjectBridgesParserTest` covers unchanged small images,
the size boundary, large landscape/portrait PNGs, odd JPEG dimensions, invalid image
data and CAPTCHA responses returned while requesting bridges. Test bitmaps are
recycled after each case; no external bridge requests are made.
All six notification producers reference their packaged drawables directly;
resource-name lookups, fallback helpers and the service icon's obsolete keep rule
are removed. `NotificationIconsTest` posts each notification through production
code and verifies the resource ID and drawable loading on the device. It cancels
test notifications and removes channels created by the test. No VPN, root commands
or network checks are started; notification permission must be enabled for the
isolated test app.

Module presenters retain their log listeners while the interface is open,
including stopped/faulted states, and remove them when the interface closes.
Stopped, faulted and uninitialized modules deliver empty state updates without
reading log files, allocating parsers or requesting I2P's HTTP status page.
The existing parser loop resumes reads when a module starts; no startup broadcasts
or additional timer is needed. `LogListenerCleanupTest` covers idle reads,
recovery and inactive-listener cleanup; `PresenterLogRecoveryTest` covers presenter
subscriptions through stop/recovery, interface closure and explicit stop requests
for DNSCrypt, Tor and I2P. Main STOP and unchecked module controls send stop
requests instead of toggling transitional modules back to start. Initial active
displays retain a pending refresh, ensuring an early STOPPED update clears the
status and indeterminate progress. Stop requests remember the observed state,
so unchanged callbacks before stop acknowledgement preserve the stopping display
and disabled control. Tests also cover duplicate stop suppression, saved recovery
state and the initial starting display before command acknowledgement.
Startup labels use the current runtime state rather than persisted running flags.
An uninitialized module shows the inactive display, preserving saved recovery
flags and scheduled work until its actual state is known. Regression cases cover
stale saved flags with both readiness values for all three modules and retained
bootstrap logs that must not restore an active display after force-stop.
UNDEFINED updates preserve recovery flags without a stopped-by-system notification.
Once STOPPED is confirmed, a saved running flag triggers the existing notification
and status-update request once, then clears the flag. Repeated STOPPED updates
and modules that were not saved as running do not repeat the notification.
Service commands are intercepted without starting modules;
cancellation of service startup/restart continuations is outside this UI fix.
`ModulesStateLoopFaultTest` also covers the service shutdown cadence: module or
firewall transitions, unready modules and the idle shutdown countdown use fast
polling; stable background modules and firewall-only sessions retain slow polling.
An existing rules cooldown does not delay cleanup when all three modules are
stopped or faulted, while running modules retain the cooldown. Rule updates still
reset the idle countdown, and a running firewall keeps the service alive.
The idle countdown uses five fast passes. Timer shutdown cancels pending state-loop
callbacks and closes its rules-result owner in every mode, including root mode;
already-queued state checks cannot rearm callbacks after cleanup. Regression cases
verify cancellation of a pending eight-second cooldown, queued checks and repeated
cleanup in root, VPN and proxy modes. A paused root rule update also verifies that
cleanup returns without waiting for the scan and that its completion cannot
schedule a new cooldown afterward.
Root shutdown allows up to 30 additional seconds for submitted rules and their
scheduled retry to settle. Each submission has its own completion callback;
only full replacements supersede older results and retries. Partial TTL or fast
updates cannot hide an earlier failure, and a pending or failed update forces a
full rebuild instead of a fast update. Pending earlier batches
still prevent shutdown, and closing the owner cancels retries and ignores late
results. Existing command-result broadcasts remain available to other consumers.
`IptablesCommandResultHandlerTest` covers completion ordering, retry ownership, superseded and
closed callbacks, rejection and repeated-error suppression without running root
commands. `RootExecutorQueueTest` checks result delivery as well as queue teardown;
the state-loop fixture covers pending work and the bounded shutdown grace.
The same shutdown grace covers ownership/SELinux repair batches and kill-switch
network restoration, including its three-second scheduling delay. Ownership
repair remains pending until every batch completes; duplicate callbacks do not
release another batch. Network restoration clears saved Wi-Fi/mobile-data
requests only on successful completion, retains them on rejection or failure,
and cancels an undispatched task when its owner closes.
`ModulesStateLoopFaultTest` covers ownership-repair completion and rejection.
`ModulesIptablesRulesShutdownTest` covers restoration scheduling, completion,
failure, rejection, cleanup and overlap with pending iptables work. Service calls
are intercepted without opening root shells or changing device networking.
Shell-opening retries propagate cancellation instead of catching it as another
open failure. Executor shutdown releases the active completion receiver without
reporting a command timeout or changing root availability. Regression cases cancel
during the retry delay and simulate cancellation from shell opening, using a
fake `RootConsoleFactory` without opening a real root shell. Production supplies
the factory through the executor's single injected constructor.
Leaving root mode requests cleanup through the existing service-owned state loop,
including when the service must first be started. That owner tracks completion
and retries after switching to VPN or proxy mode as well. Retries in those modes
request root cleanup, not a VPN/proxy rules refresh, and returning to root mode
before cleanup runs requests a fresh root configuration instead of clearing it.
Regression cases cover partial/full update ordering, pending-work fast-update
suppression, mode-switch cleanup dispatch, cross-mode shutdown waits, and
obsolete cleanup after returning to root mode. Processing cleanup ends the current
pass; the next fast pass reads the new mode before applying rules. A regression
changes the mode after the old snapshot is captured, verifies no old-mode rules
follow cleanup, and checks that the next pass consumes the new mode's update.
Non-root module completion queues a state check on the existing timer executor,
waiting for thread termination so a successful exit does not wait for a slow poll.
Tests cover all three modules, notification before thread termination, queued
checks during timer shutdown and detached root starters. Automatic restart paths
retain their existing restart command and fast-polling request.
Exit notifications use a shared observer rather than retaining the service that
started a module. The current service registers with its timer and unregisters
before timer shutdown. Recreation regressions cover surviving DNSCrypt, Tor and
I2P threads, exits queued before shutdown, exits between service instances and
exits after replacement. A late cleanup from the previous service cannot remove
the replacement listener; queued exits are forwarded when their old timer closes.
Tor state transitions also refresh the identity menu without depending on a
bootstrap-success log or screen rotation. Repeated identical logs still process state changes, while stable
states avoid repeated menu refreshes. Menu visibility uses the activity's single
state rule: starting, running, stopping and restarting are visible; stopped,
faulted and uninitialized states are hidden.

`ConnectionRecordsConverterTest` covers runtime firewall/IPv6 settings, late VPN
DNS initialization without recreating the converter or receiving root-command
broadcasts. Settings refresh once per existing conversion batch; root UID-rule
preparation remains separate. In VPN mode, existing connectivity callbacks cache each physical
network's capabilities and publish the selected transport's metering in `ModulesStatus`;
conversion never queries Android connectivity services. VPN capabilities cannot
override physical-network metering. Root mode instead follows the app's actual
default network, including another VPN when it applies to InviZible. Default-network
callbacks supply metering on Android 8+, where initial capabilities are guaranteed;
Android 6–7 and callback-registration failures use a connectivity-broadcast fallback.
On Android 6–7, that query uses `isActiveNetworkMetered()` when the default network
is known: VPN capabilities on those releases can omit `NOT_METERED` even over
unmetered Wi-Fi. Missing capabilities still produce the conservative metered result.
Physical callbacks cannot overwrite root
metering. The fallback queries metering only on connectivity events, respecting the
default VPN in root mode and selecting a physical network in InviZible VPN mode.
Unknown connectivity and network loss are treated as metered. Pending reverse
lookups are dropped on the next conversion, and the worker checks shared metering
before starting each lookup. An already running lookup retains its existing timeout.
Network regressions cover metered LTE alongside an unmetered VPN, preferred Wi-Fi,
secondary LTE capability updates, return to LTE and network loss. Validation is
evaluated per network, so another cellular network cannot invalidate the primary
connection. Cellular networks explicitly advertising IMS, emergency IMS, MMS or SUPL
without `INTERNET` are treated as service-only on every supported Android version.
`INTERNET`, DUN and enterprise roles override this exclusion, even on a network
also advertising a service role. Missing `INTERNET` alone never excludes cellular
networks with unknown or other purposes, so availability and cellular/roaming policy
classification remain available. The shared check applies to `NetworkChecker`
classification, roaming, network-selection fallbacks and physical callbacks. Becoming
service-only removes a tracked cellular network through normal loss handling;
becoming eligible again restores availability.
Excluded networks cannot trigger further link-property work or keep connectivity
available after the last usable network disappears. Wi-Fi and Ethernet retain LAN
support without `INTERNET`; eligible cellular networks do not require `VALIDATED`.
Unknown capabilities retain existing recovery
behavior until Android supplies them. The legacy SIM-roaming fallback requires usable
cellular data. `NetworkCheckerTest` covers transport classification, service roles,
override roles, unknown-network and roaming eligibility, and that roaming gate;
callback regressions cover IMS-only delivery, coexistence with Wi-Fi, capability loss,
recovery, excluded-cache cleanup and continued cellular availability without `INTERNET`
across availability, link-property and handover events. Regressions also cover independent validation for
two cellular networks and the IMS-only case. Converter tests
verify cached metering changes and repeated conversions without connectivity queries.
They do not change actual Wi-Fi/mobile connectivity.

Packet-record identity includes the destination port in both equality and hashing.
The converter regression keeps TCP and UDP services on ports 443 and 993 distinct
through map deduplication and conversion, while repeated traffic to the same service
still replaces its previous timestamp. VPN and NFLOG collection share this identity;
their existing record limits remain unchanged.

PTR recognition covers both `.in-addr.arpa` and `.ip6.arpa`. Converter regressions
verify that successful address-free PTR records are not marked blocked in VPN mode,
DNS errors remain blocked, and root mode hides both reverse-DNS families while
retaining ordinary DNS records. Similar names without the suffix boundary remain
ordinary records.

Each conversion builds temporary query-name and IP indexes over its DNS entries.
DNS merging and blocked-result suppression visit only entries from the original
query, using the answer owner when the query name is absent. Shared CNAME targets
never join unrelated queries into a false chain or copy their addresses into each
other's entries. Genuine CNAME and address records retain their original query name
throughout a response, including answers received before aliases. Suppression still
requires the full chain to match. Records for the same query still share a group;
individual DNS transactions are not distinguished. Packet association visits
successful entries containing the destination IP and retains newest-entry order,
including addresses
added to older entries. Entries retain their original output positions
and shared references, so later merges remain visible to already associated packets.
Indexes are discarded after conversion, with no persistent cache or timer.
Cost still depends on the number of matching entries; one query or shared IP can
require visiting multiple entries. Regressions cover query-scoped alias merges,
separate queries sharing CNAME targets, missing-query fallback, shared IPs,
blocked-result suppression, IPv6 failures, chronological association,
conversion isolation and a 512-record
batch. The large-batch test reports elapsed conversion time without a timing
assertion, allowing comparison with the previous implementation on the same phone.

Synthetic sequences in `ConnectionRecordsConverterTest` also pin query-name
fallback, distinct query/answer/CNAME ordering, duplicate-answer deduplication,
dual-stack TCP/UDP association and original timestamps. Blocked-result suppression
must match the full chain; blocked DNS entries cannot replace successful packet
associations, and packet policy remains independent of DNS success. Rejected DNS
names cannot supply associations, and an empty batch clears earlier output.
These cases use controlled records and a paused reverse-lookup worker without
external DNS requests or production correlation changes.

VPN packet observations retain their selected Java routing role (`direct`, `tor`,
`proxy`, `dnscrypt` or `i2p`) separately from their outcome. A null final `Allowed`
result marks a recorded VPN packet as `blocked`, including rejection during reload,
unsupported protocols and forwarding denied because the network is unavailable.
Rejected packet records store no route and remain red even when current firewall
settings change. Blocked/unsuccessful entries show their outcome without a routing
suffix; permitted packet entries append their selected route.
Routing and outcome display labels are temporarily embedded in the presentation mapper.
Permitted VPN packets and successful VPN DNS observations use `ALLOWED` without
adding an `allowed` label to the display; legacy/root observations retain
`UNSPECIFIED` when no routing decision was captured. Domain-only
unsuccessful VPN DNS observations append `blocked/failed` without the usual resolver
label. All domain-only entries omit routing labels, including hostname exceptions
(`.onion`, `ipv4only.arpa` and local names/reverse names), because DNS records do
not expose the request transport. Packet entries retain their actual selected
route even when associated with one of these DNS entries. DNS records carry no
direction metadata and do not perform a separate hostname-route lookup.
Legacy/root observations
keep their original format. Routing metadata participates
in packet identity, so a later observation through another route does not replace
the earlier one. Forwarding roles are assigned when rules are prepared, independent
of configured service ports. No connection-success probes are introduced.
Native UDP DNS question parsing precedes the existing Java policy callback.
Java applies `.onion`, NAT64-discovery and local-name exceptions to the returned
forwarding endpoint and logs that same route, including packet-only entries.
Exceptions retain forwarding, network-availability, Tor DNS and LAN-bypass gates;
forwarding eligibility is checked at the hostname helper's call sites.
TCP and external UDP proxy routing remain unchanged. Questions are parsed once
on the packet path, without another callback, lookup, timer or retained cache.
Malformed questions are rejected before policy and socket creation; existing
multi-question FORMERR handling remains in UDP. JNI fault injection covers the
additional question string and field, including reference cleanup on failure.
The direct UDP fixture wrapper lives in test support and validates DNS questions
before calling the production handler; production packets enter through `handle_ip()`.
The production DNS-policy API marker selects this wrapper and the matching JNI
packet signature for both current builds and baselines; older baselines retain
their original UDP entry point and JNI signature.
Baseline export includes `udp_proxy.c` when present in the selected revision and
removes a cached copy when switching to an older revision without that source.
IPv4/IPv6 dispatch tests cover ordinary questions, non-query messages, malformed
names/fields and binary wire labels. Binary bytes are made safe for JNI without
changing matches against the ASCII exception names or suffixes.

`UdpProxyPolicyTest`, `ConnectionRecordsConverterTest` and
`ConnectionLogRoutingTest` cover route precedence, forwarding roles, disabled
logging, ICMP echo identifier 53 retaining its direct label while TCP/UDP DNS
keeps its resolver label, final denial outcomes, unavailable-network forwarding rejection and
recovery, route-aware identity, domain-only outcomes and existing
log formatting. Allowed packet-only observations to configured VPN DNS servers
remain hidden, regardless of route metadata; denied observations and other
resolver addresses retain their existing visibility. Visible port-53 packets do
not initiate reverse DNS lookups.

The converter's reverse-DNS cache synchronizes reads, writes and LRU eviction and
retains at most 512 results shared by positive and negative entries. Successful
results expire after 15 minutes; empty, address-only and failed results suppress
retries for 30 seconds without adding a hostname to the displayed record. These
are fixed cache lifetimes because the reverse resolver does not expose PTR TTLs.
Expiry uses monotonic time, sampled once per conversion and at lookup completion;
reads do not extend lifetimes. Entries expire on access without timers or scans.
Queued and in-progress addresses remain deduplicated through completion. A full
queue does not retain a pending marker for a rejected address; metering changes and
stopping remove only queued markers, preserving the in-progress address until its
worker releases it. Stopping also cancels the worker; a replacement starts on a
subsequent conversion after that worker finishes. Cache contents survive stopping.
Cancellation is checked after resolution so a resolver that swallows interruption
cannot publish a late result or continue consuming the queue. Converter regressions
exercise concurrent conversion/cache updates through capacity, cache reuse after
restart, idle and in-flight cancellation, non-overlapping workers, parent-scope
cancellation and restart after cancellation. Regressions also cover positive and
negative expiry boundaries with controlled timestamps, retry suppression after
exceptions and empty results, queue overflow, and in-flight deduplication while
metering clears queued work. Resolver responses are
controlled; these tests do not send external DNS requests.

`NetworkCheckerTest.liveServiceOnlyCellularNetworksAreExcludedFromSelection` uses
argument `liveServiceOnlyCellular=true` to check actual service-only carrier networks
against transport classification and VPN network selection. It skips when none are
visible to the test app, including restricted IMS networks hidden by Android.
The enterprise override regression runs on Android 12+ with controlled capabilities;
it does not require an enterprise subscription.

On Android 15+, satellite-only transport participates in physical network callbacks,
connectivity detection and VPN network selection. Satellite uses the existing mobile
data and roaming firewall policies, with roaming and metering taken from network
capabilities. Within each validation tier, selection prefers Ethernet, Wi-Fi,
terrestrial cellular, then satellite. Satellite and cellular have separate transport
IDs so their cached properties and validation do not overwrite each other. Explicit
service-only filtering also applies to satellite networks. Controlled regressions
cover satellite-only classification, roaming, VPN exclusion, independent transport
priority, metering, Wi-Fi handover and service-only loss/recovery. They do not prove
connectivity through a real satellite provider.

`ModulesReceiverMeteringTest` covers root default-VPN metering changes, exclusion
from another VPN, handover and loss, late events after replacement or shutdown,
mode changes, real default-callback registration/cleanup and the broadcast fallback.
On Android 6–7, a live-network regression verifies initial metering delivery through
the real connectivity broadcast and repeated receiver registration/cleanup against
Android's metering API, independently of the production query. A separate regression
requires a covering VPN without `NOT_METERED` over an unmetered connection and checks
that the production query returns unmetered; it skips when those conditions are absent.
VPN scenarios use controlled callback payloads; they do not start another VPN app.
The opt-in `liveWifiCellularHandoverUpdatesMetering` test requires instrumentation
argument `liveMeteringHandover=true`. It reports `wifi_ready`, `cellular_ready` and
`wifi_restored` while checking the real default network and cached metering. Switch
Wi-Fi off after the first stage and back on after the second. Each stage allows
three minutes; the test itself does not change network settings. Start on unmetered
Wi-Fi with working metered cellular data and no VPN covering the test app. Restore
Wi-Fi even if a stage fails.
On Android 8+, an independent default-network callback observes the system events
and capabilities used for comparison. This also works with VPN lockdown enabled:
lockdown can hide the synchronous active-network query while callbacks still report
the selected network. These checks validate metering, not Internet access through
lockdown. Android 6–7 use the active-network query for network identity and
`isActiveNetworkMetered()` for metering comparison.
The opt-in `liveNetworkLossAndRecoveryUpdatesMetering` test uses argument
`liveMeteringNetworkLoss=true`. After `wifi_ready`, enable airplane mode with Wi-Fi
off. It reports `network_lost` only after the default network disappears and cached
metering becomes conservative. Disable airplane mode and restore Wi-Fi to complete
`wifi_restored`. The same three-minute stage deadlines and no-VPN requirement apply.
The Android 8+ opt-in `ModulesReceiverLinkPropertiesTest.liveVpnModeMeteringFollowsPhysicalNetworks`
test uses `liveVpnMetering=true` with the main-profile InviZible VPN running. It
registers the production physical-network callback in the isolated fixture, using
real Wi-Fi/cellular events while intercepting service commands and disabling module
restarts in that fixture. It checks Wi-Fi, cellular, return to Wi-Fi, network loss
and recovery against Android's physical-network capabilities and cached metering.
Online stages require a VPN as the test app's actual default network. Status reports
include whether that VPN advertises itself as unmetered. Each stage allows three
minutes; switches remain manual and the installed VPN is not stopped by the test.
The opt-in `ModulesReceiverMeteringTest.liveDefaultNetworkFollowsVpnInclusion`
test uses `liveVpnInclusion=true` with the installed InviZible app as VPN provider
and the isolated test package as a root-mode metering consumer. On Wi-Fi, exclude
the test package entirely from the VPN after `vpn_included`, then include it again
after `vpn_excluded`. Each stage checks both the applicable network's identity
(VPN versus direct Wi-Fi) and matching cached metering. Equal metering values are
valid when the VPN inherits Wi-Fi's metering; a VPN marked metered also exercises
the differing-value case. The test does not require root access or alter the VPN
configuration itself. Each stage allows three minutes.

Meek-lite bridge import supports both `url=... front=...` and
`targets=URL|front+front,URL|front` forms, preserving target separators and
rejecting empty front names. URLs must explicitly use HTTPS. Parameter order is
unrestricted. Latency checking collects all targets' fronts (or URL hostnames
when no front is supplied), removes duplicates and tries them in shuffled order
until a reachable address is found. A resolved fallback address is used only
after all candidate domains fail reachability checks. Snowflake and Conjure use
the same multi-domain selection, including deduplication and cancellation between fronts.
Other bridge transports retain their existing address-selection behavior.
`BridgeCheckerTest` covers both input formats, the bundled meek-lite bridges,
HTTPS enforcement, parameter ordering, fingerprints and malformed front lists.
`BridgePingHelperTest` checks multi-domain reachability, deduplication, final
fallback, address/hash mapping, private-address filtering, cancellation, Snowflake
and Conjure multi-front recovery, single-front fallback and the unchanged WebTunnel
fallback. Numeric IPs and controlled reachability results avoid external DNS
requests and network connections.

`DnsResolutionTest` checks mixed A/AAAA outcomes for UDP and DoH. Data sources make
one record-type query; the repository combines families and CNAME results into
`DnsResolutionResult`, retaining addresses and failure information without caller policy
flags. Ordinary lookups use available addresses and throw only when a failed lookup
provides none. Exclusion refresh rejects incomplete results and retains that
hostname's saved addresses. Both families are attempted even after a failure; no immediate retries
or timers are added. Coverage includes all four result states, alias failures,
cancellation/interruption and the DNSCrypt, Tor DNS and DoH interactor paths.
The older batch helper retains its regression coverage for either family failing
and a successful retry replacing saved dual-stack addresses.

Exclusion entries store successful addresses per hostname. Failed or empty
refreshes keep those addresses, while new unresolved hostnames show "No addresses
found" and do not block unrelated changes. Invalid input is rejected before any
lookup. The ViewModel owns editor resolution, runs one lookup at a time,
and saves routing changes as results arrive; dialogs launch no DNS work. Reopening
the editor and existing periodic refresh retry valid hostnames. Editor hostname
lookups retry failed, partial or empty results up to three attempts, waiting
500 ms and then one second. Each attempt uses the same single lookup slot,
released during cancellable waits so other entries can progress. Saved addresses
remain in use until a complete, nonempty result arrives. Disabling/deleting an
entry, refreshing again or clearing the ViewModel cancels its retries. Reverse
DNS for manually entered IPs is not retried. No background retry timer is added.
`UnlockTorIpsViewModelTest` and `TorIpsInteractorTest` cover validation, independent
saves, empty/failed/partial responses, process recreation, shared IPs, deletion
during resolution, edits between hostnames and IPs, all four lists and IPv6 filtering.
Manual IPs remain usable without reverse DNS. Controlled results make no external
DNS requests.

Unresolved hostnames display 35 dots with one raised dot moving left to right
and wrapping to the start while their lookups are queued or running; failures
show "No addresses found" only after completion.
Cached addresses stay visible during refreshes. The adapter updates the existing
IP TextViews using precomputed text spans and a single 100 ms callback while
resolving rows are visible. Scheduling stops when results arrive, rows are
disabled/removed, or the editor stops or destroys its view. Resolution state is
presentation-only and is never
saved as an IP address. `DomainIpAnimationTest` checks the dot cycle, result
replacement, disabled rows, removal, stopping/resuming and cached/manual IPs.
ViewModel regressions check initial/queued loading, failure completion and retry
without retaining placeholder text.
Retry regressions cover enabling a hostname after an exception, list refreshes
with empty/failed results, early success, exhausted attempts and cancellation
during the retry wait.

Exclusion snapshots, configured entries and routing addresses use a dedicated
repository over the existing app SharedPreferences. Writes update memory before
returning and retain asynchronous disk persistence; the generic preference
helper remains unchanged. The singleton interactor serializes exclusion updates.
`SitePreferencesConsistencyTest` uses the production storage and a paused generic
preference dispatcher to check rapid worker results, immediate routing reads and
deletion before queued generic writes drain. `UnlockTorIpsRestorationTest` restores
saved fragments with fresh ViewModels for device and tethering lists, checking
list loading and subsequent edits without running DNS. Retained ViewModels keep
their existing state during ordinary view recreation.

Migration preserves the old combined routing addresses until the originally
enabled hostnames resolve or are removed/disabled. While unresolved legacy hosts
remain, the old combined addresses cannot be attributed individually and remain
protected; new resolved entries and manual IPs can still be added independently.

`DnsResolverTest` checks parsed DNS response codes for forward and reverse lookups
through the resolver shared by UDP and DoH. Server errors throw instead of becoming
empty results, allowing IP refresh to retain saved addresses and retry. NOERROR
without answers and NXDOMAIN remain empty results, including NXDOMAIN with CNAMEs.
Successful IPv4, IPv6 and PTR answers are retained; tests make no network requests.

IP refresh makes one resolution attempt per domain without an immediate retry or
sleep on failure. `TorRefreshIPsWorkTest` covers successful, empty and timed-out
lookups with a controlled resolver; no external DNS requests are made. Existing
batch-level WorkManager retry scheduling remains unchanged. If a lookup throws,
the affected hostname keeps its saved addresses and the worker requests a retry;
other hostnames in the same list can still update. Empty responses also preserve
previous addresses. Coverage
includes both routing choices, partial failures, explicit IPs and complete updates.
Cancellation is checked before and after each domain lookup, before saving,
and between device and tethering batches. Interrupted refreshes
preserve the interrupt flag and do not request a DNS retry. Cancellation tests
verify no further lookups or partial routing writes, while a completed device update still
requests rule reconciliation if cancellation prevents the tethering batch.
An in-flight blocking lookup may still need its existing socket timeout to finish.

IP-refresh work is cancelled even when the saved interval is zero. Interval edits
persist and reconcile the schedule under the same lock as lifecycle starts/stops,
so an older start cannot recreate disabled work or overwrite a new interval.
Positive intervals schedule work only when Tor is running or autostart is enabled.
`UpdateIPsManagerTest` checks the real WorkManager queue and settings callback,
including cancellation, interval replacement, controlled overlapping starts/edits,
invalid input and retaining the existing constraints and delay. The tests cancel
their work before execution and make no external DNS requests.

ARP scanning cancels its periodic task on cellular-only or unavailable connections
and resumes on an eligible connection, preserving the ten-second scan interval.
Stopping a paused scanner explicitly runs cleanup instead of waiting for a timer.
`ArpScannerTest` covers cancellation, duplicate pause/resume events, an idle period
across the former scan deadline, executor shutdown and late connectivity events.
Real local-shell regressions inject close failures while active and paused,
checking executor termination, shell callback-thread cleanup and reference release.
These controlled lifecycle tests do not measure LTE battery consumption.

Notification statistics pause their scheduled traffic sampling while the screen
is non-interactive and refresh immediately on screen-on. Totals and sampling
baselines survive the pause; the first speed reading averages over that interval.
`UsageStatisticTest` in the app instrumentation suite covers screen-off startup,
immediate resume, duplicate events, stale callbacks, the long-period transition,
and timer cleanup. Statistics reuse `ModulesReceiver` and the shared interactive
flag; the service attaches and detaches the statistics callback. Screen state is
updated before dispatching asynchronous connection checks, so delayed workers
cannot reverse newer screen events. Receiver registration and statistics startup
read the actual initial power state, including screen-off service startup.
Regressions also cover worker reordering and detachment at service cleanup.
A real-executor regression checks that sampling stays paused across a scheduled
deadline and that stopping updates terminates the executor.

`LogListenerCleanupTest` in the app instrumentation suite verifies stale weak
listener cleanup across DNSCrypt, Tor, I2P log/HTML and connection-record
interactors. Cleared listeners no longer keep the log loop alive, including
when there are no records to convert. Tests also cover live listener delivery,
inactive listeners and preserving a replacement registered during cleanup.

Internet recovery probes retry every ten seconds while the screen is interactive.
While the screen is off, signal/capability timers reuse a confirmed success for
less than sixty seconds on the unchanged network and DIRECT/Tor route. While
interactive, automatic requests refresh even a recent success. The age uses
elapsed realtime, including sleep. Delayed callbacks recheck freshness
when they execute; optimistic availability assignments are not confirmed successes.
Automatic requests join an active check without resetting its backoff; requests
needing a fresh result during cancellation wait for cleanup and run a replacement.
Network and route changes, explicit retries, Tor readiness and suspected failures still request
fresh results; idle-exit handling is unchanged. Screen-on does not claim the shared
delayed-check slot, and executed or rejected timers release that slot.
Instrumentation covers screen-off reuse/expiry, interactive refresh, invalidation,
explicit bypass, failed-loop backoff, duplicate capability timers and screen-on scheduling.
While non-interactive, retries back off for 10, 10, 20, 40, 80 and then at most 120
seconds within the twenty-minute loop, including when no network is available.
The existing screen receiver wakes a pending backoff on screen-on without
invalidating successful results or in-flight probes. Screen-on during a probe
does not queue a wakeup for the subsequent retry; failed probes retain their
normal delay, including when the screen turns off again before they finish.
Screen-off does not wake the checker; progressive retries start from ten seconds
after interactive failures.
Controlled-clock tests cover both transitions, DIRECT and Tor wakeup, fixed
interactive retries, unavailable networks and preserving successful probes.
I/O errors add no separate delay. Meaningful network changes, module startup/restart
and Tor readiness request quick retries; ordinary repeated checks preserve the wait.
When Tor reaches STOPPED or FAULT with DNSCrypt or the firewall still running, the state
loop requests a fresh non-Tor check, invalidating cached Tor success and any
in-flight Tor result. The check waits for transient module states and the
rules-update cooldown to finish. FAULT permits state and rules updates for every
module, so a failed module cannot indefinitely block the check. Tests cover I2P starting, restarting,
stopping or faulted, blocked rules updates, retry-wait reset and duplicate
suppression, with DNSCrypt, only the firewall or neither service running.
No live modules are stopped by these regressions.
Fault states remain visible and persisted as FAULT. Routing treats them as
STOPPED when choosing root rules, DNS forwarding, VPN IPv6 routes and DNS servers, IPv6 packet
policy, VPN/TTL shutdown and foreground-service recovery. Instrumentation covers
DNSCrypt-only, Tor-only and firewall-only fallback, all-failed shutdown, readiness
cleanup, duplicate suppression and avoiding a cooldown when no module is active.
Root commands and service intents are intercepted; no real root rules or VPN
interfaces are applied by these tests.
Changes during a probe discard its result before listener notification. The checker
also compares the selected DIRECT/Tor route with current Tor availability before
committing a result. A route change immediately retries using the current route,
even without an explicit retry request; unchanged availability preserves the result.
Regressions cover both directions, stale success and failure, and state changes
that leave the selected route unchanged.
Network changes invalidate completed successes immediately, including availability
callbacks received after the checker stopped. A normal check request also invalidates
a cached success from the other DIRECT/Tor route before starting its replacement.
Tests verify invalidation before and during replacement probes in both directions;
repeated requests on an unchanged route preserve cached success without another probe.
Starting a pending recovery also clears an optimistic availability assignment,
including when a probe is already running. Regressions exercise the real network
availability callback and verify invalidation without another recovery signal.
The Tor presenter ignores connection callbacks while Tor is stopping, stopped,
faulted or undefined, before logging Tor readiness or considering update checks.
Presenter regressions also preserve success/failure handling in active Tor states.
Bootstrap completion in the presenter preserves cached connectivity and leaves
the readiness-triggered probe to the module state loop, avoiding a duplicate check.
Early success keeps the presenter subscribed until Tor is ready, so the readiness
result can trigger update handling even before the queued bootstrap UI callback.
Instrumentation covers that ordering without issuing another presenter probe.
Recovery acceptance and result commits share a lock; replacement jobs wait for cancellation
to finish. Network tracking caches transport IDs by `Network`, so loss works without
platform capabilities and preserves availability when another transport remains.

Controlled-clock instrumentation covers backoff/reset timing, stale DIRECT and
handover results, conflated changes, listener-triggered recovery, cancellation
before startup and during waits, successful recovery and the overall timeout.
Callback tests cover duplicate events, secondary/last-network loss, missing
capabilities and cached network cleanup. VPN filtering uses the callback's
`NOT_VPN` capability without another platform lookup; tests cover all combinations
of that capability and the VPN transport flag.

Tor recovery confirms failure through the existing checker before configuration
reloads or full restarts. Confirmation wakes probe backoff and waits for a fresh
Tor result; success, network/Tor changes, cancellation or an inconclusive check
suppress the action. Tests cover ready and bootstrapping Tor, suspended probes,
timeouts, cancellation, stale confirmations and preserving cached consensus until
a full restart is confirmed. Timer tests intercept service commands and use an
isolated cache directory; they do not restart a running Tor instance.
Final network lookups run before confirmation validation, while its identity is
still retained. Regressions inject network changes and cancellation during that
lookup, and Tor-state changes or cancellation during the restarter's final cached
availability read, verifying that reloads, full restarts and cache deletion are
suppressed.

The `:native-tests` Android library module runs the native regressions as standard
Android JUnit instrumentation tests. Run a source-specific test class from
Android Studio, or run the whole module on a connected ARM/ARM64 device or
x86-64 emulator:

```sh
./gradlew :native-tests:connectedDebugAndroidTest --configure-on-demand
```

Use JDK 17+ (including JDK 21), the project's Android SDK/NDK, and API 23+.
`--configure-on-demand` avoids configuring unrelated app flavors and their
owner-specific signing files. Set `ANDROID_SERIAL` to select a device.
Reports are written to `build/native-tests/reports/androidTests/connected/`
and `build/native-tests/outputs/androidTest-results/connected/`.

The native regression tests cover malformed packet and DNS bounds, DNS compression, JNI
credential byte limits, failed TCP setup, socket/file cleanup, event-loop
shutdown, UDP forwarding and redirects, IP options/extensions, TCP data and
shutdown, SOCKS5 negotiation, DNS answers/blocking, ICMP, and DHCP offers.
They also inject allocation, mutex, pipe, and descriptor-configuration failures;
check initialization retry and partial-session cleanup; preserve TCP queues on
allocation failure; and exercise bounded logging and JNI exception-reporting failures.
UDP and ICMP handler cases reject truncated headers and offsets past the packet
end for both IP versions without creating sessions or opening sockets.
ICMP receive cases drop one-to-seven-byte datagrams before accessing echo fields,
then forward valid replies with restored identifiers. Both temporary allocations
and reused scratch buffers are covered, along with the existing zero-length stop
behavior. An independent byte-oriented checksum reference checks IPv4/IPv6 replies
at minimum, odd/even and larger lengths, and IPv6 forwarding with and without a
Hop-by-Hop header. ICMPv6 pseudo-headers use the ICMP message length in network byte
order and protocol 58, excluding any IPv6 extension headers.
External SOCKS5 UDP forwarding uses UDP ASSOCIATE with one protected TCP control
socket and one protected UDP relay socket per selected flow. Tor-selected UDP
remains blocked by the existing policy (including its explicit direct-UDP
exceptions); external-proxy bypasses, firewall rules, IPv6 restrictions and local
DNS forwarding retain their precedence. Policy explicitly marks external UDP
routes, so negotiation failures never fall back to direct traffic. ICMP proxying
is still unsupported. DNS replies received through the relay use the existing
filtering and mapping-cache parser without additional DNS lookups.

External SOCKS5 proxy endpoints may use a different address family from the app
destination. TCP selects the proxy transport family from its numeric address,
while SOCKS requests retain the original destination family. CONNECT replies
are validated using their own IPv4/IPv6 bound-address type, independently of the
destination. Existing mapped
loopback behavior for `127.0.0.1` is preserved. Invalid proxy addresses fail
without attempting a connection or falling back to direct traffic. UID recovery
checks the actual proxy endpoint family and port; matching routes remain open,
while changed endpoints require reconnecting. UDP independently selects the
control and negotiated relay families. A remote proxy address no longer blocks
IPv6 app traffic by itself; explicit IPv6-blocking settings still apply.
Reaching an IPv6 destination over an IPv4 proxy transport requires the proxy to
provide IPv6 egress; UDP also requires a reachable relay and UDP ASSOCIATE support.
These changes add no timers, owner lookups or per-packet allocations.
The TCP regression uses real local IPv4/IPv6 listeners for all destination/proxy
family combinations, verifies destination encoding, differing CONNECT reply
families, stream data and invalid-address cleanup, and extends UID recovery
coverage with matching/mismatching remote proxy ports. App policy cases
cover both transports/families, remote/local proxies, explicit IPv6 blocks,
DNSCrypt forwarding and bypassed apps. These fixtures do not establish remote
proxy connectivity or IPv6 egress on an external network.

The VPN interface MTU is always 1500, including with Tor or an external SOCKS5
proxy enabled. The builder and native TCP MSS calculations use the same constant;
proxy toggles do not change the MTU or require interface replacement for that reason.
Tunnel reads retain the 1500-byte maximum.
The TCP regression checks generated IPv4/IPv6 SYN-ACK MSS bytes in network order:
1460/1440 with or without the external proxy. It toggles proxy
mode in both directions, uses temporary and reused output buffers, and checks
packet checksums independently and allocation/socket balance. The regression
fails against the previous host-order MSS serialization. SYN-ACK fingerprints
intentionally differ from revisions preceding these MTU/MSS corrections; strict
baseline comparisons require a baseline containing the corrections.
The IP regression checks the constant MTU, IPv4/IPv6 MSS, enable/disable transitions,
Tor-only configuration, JNI queries against differing native state, full-size
tunnel reads and allocation cleanup. App `VpnMtuTest` checks the Java/JNI binding
and interface-builder equality without establishing a VPN. Its offline fixture
uses the public `NetworkInfo` constructor on API 30+ and the existing framework
constructor through reflection on older devices, without requiring an active network.
Remote SOCKS5 UDP
framing can exceed the relay path MTU for large datagrams; packet-size error
handling remains necessary, and IP/SOCKS fragmentation remains unsupported.

Association state is allocated only on demand, with at most 16 live associations.
UDP proxy admission validates the numeric proxy endpoint, port range 1 through
65535 and credential lengths before allocating association state, reclaiming
capacity or opening sockets. Both credentials may be empty for no authentication;
otherwise both must contain 1 through 127 encoded bytes. Invalid settings fail
locally without evicting an existing flow or changing capacity-scan deadlines.
The parsed endpoint is reused for connection setup; handshake checks remain as
defensive validation. No resolver, timer or work on ordinary direct traffic is added.
Only when admission reaches that limit, one session-list scan closes expired proxy
associations using their unscaled ordinary timeout (20 seconds during negotiation).
If still full, it closes the oldest ready association idle for at least 60 seconds.
An unsuccessful scan starts a 100 ms monotonic cooldown: further full-capacity
admissions are rejected without rescanning until that deadline. Rejections do not
extend it. Successful reclamation starts no cooldown; closing any live association
clears it, and spare slots remain immediately usable. The check runs only during
proxy admission and adds no timer or wake-up. Failed clock reads or readings before
the last scan bypass throttling; unrepresentable deadlines are omitted.
Recent traffic and unexpired handshakes remain protected; otherwise the new flow is
rejected with the existing bounded feedback. Reclaimed records leave the lookup
index so later traffic can reopen immediately, but remain until normal cleanup so
queued epoll events stay safe. Usage accounting follows normal UDP cleanup.
Reclamation sends no errors for old traffic. It adds no timers, periodic
work or allocations. Failed/backward clock reads cannot establish idle eligibility.
Pressure reclamation loses the relay's UDP mapping: later traffic must establish
another association and applications depending on that mapping may be interrupted.
During negotiation or temporary relay send congestion, up to four datagrams are
retained in arrival order, with a 64 KiB payload limit per association. New datagrams exceeding either limit are
dropped without replacing queued packets; empty datagrams count toward the
four-packet limit. After negotiation, EAGAIN/EINTR retains the unsent head and
later traffic appends behind it. Relay EPOLLOUT is enabled only while data remains
queued and removed after draining; each event attempts at most four sends.
EMSGSIZE drops only the affected datagram when the association remains usable.
Queued copies are freed after sending/dropping, failure, timeout or cleanup.
Successful uncongested sends allocate no payload copy. There are no retransmission
timers. Negotiation has a fixed 20-second timeout, then
uses the ordinary UDP idle timeout. All I/O is nonblocking in the existing epoll
loop. Idle control sockets watch for input/closure without EPOLLOUT, polling
timers or keepalives. Scatter/gather sends add the SOCKS header without allocating
a payload copy. Ordinary direct UDP keeps its socket path and session-record size;
disabled-proxy policy callbacks do not read an additional JNI field.

The UDP proxy handshake advances immediately through available request/reply
steps, including the prefix and remaining address of a UDP ASSOCIATE reply.
Normal processing is bounded to eight handshake read/write attempts per callback; short reads and
writes consume that budget, and EAGAIN/EINTR yields immediately. Epoll watches
change only when the required direction changes. The existing terminal-error
drain remains bounded by the handshake buffer so buffered rejection replies keep
their diagnostic precedence. This adds no timers, allocations or direct-traffic work.
Two IPv4/IPv6 regressions cover immediate next-request transmission, combined and
split replies, authentication, maximum-length credentials, interrupted reads,
blocked sends, one-byte writes across the work limit, idle watch masks, forwarded
payloads and complete allocation/socket cleanup. Existing handshake fixtures
expect the next request without an extra writable event.

The relay supports IPv4/IPv6 endpoints and destinations, including a different
relay address family from the TCP proxy. A wildcard relay address uses the TCP
peer's IP of the same family. No authentication and configured username/password
authentication are supported. Numeric relay addresses and unfragmented SOCKS5
datagrams are required: domain-name relay replies and SOCKS fragmentation are
rejected without blocking name resolution or direct fallback. Credentials must
have nonempty username and password when authentication is configured. SOCKS
encapsulation reduces the maximum UDP payload by its 10-byte IPv4 or 22-byte IPv6
destination header within the relay transport's UDP limit; oversized datagrams
are dropped. Connected UDP accepts packets only from the negotiated relay, and
received frames must match the original flow's destination address/port. Short,
truncated, fragmented, reserved-byte and mismatched frames are discarded.

`UdpProxyTest` uses real local TCP control and UDP relay sockets to exercise both
families, cross-family relays, authentication, split replies, datagram framing,
empty payloads, real MSG_TRUNC and recovery, malformed handshakes, refusal,
control EOF, epoll failures, stale events, handshake queue ordering and overflow,
empty queued datagrams, exact byte/count limits, allocation failures with a
partially filled queue, fatal sends while flushing the queue, bounded memory,
timeouts, owner-recovery
switches between proxy/direct/blocked routes, and cleanup.
Two congestion regressions inject temporary send failures over real IPv4/IPv6
relay sockets. They cover handshake retention, EAGAIN/EINTR, empty datagrams,
partial draining, FIFO ordering with later arrivals, overflow, MTU recovery,
allocation/epoll failures, stale events, resource balance and removal of writable
wake-ups after draining. Congestion itself is injected for deterministic coverage.
Three admission regressions cover expired handshakes before idle replacement,
the oldest eligible ready flow, the exact 59/60-second boundary, spare capacity,
recent traffic and pending handshakes, failed/backward clocks, failed allocation
after reclamation, stale relay/control events, surviving relay traffic and complete
socket/allocation cleanup.
Two additional capacity regressions cover burst rejection, the 99/100 ms boundary,
successive successful reclamations, immediate use of freed slots, invalidation
after closure, monotonic zero/failure/backward readings and deadline overflow.
They retain the real socket and allocation-balance checks; the cooldown regression
fails against the earlier unthrottled admission path.
Three configuration regressions cover malformed/empty numeric addresses, invalid
ports, incomplete credentials and missing credential terminators. They verify
rejection before association allocation or connection, preservation of a full
association table and recovery after correcting settings. Real IPv4/IPv6 control
and relay sockets validate no-auth and 127-byte username/password negotiation,
datagram forwarding and complete socket/allocation cleanup. The early-rejection
regression fails against the previous allocation-before-validation path.
JNI fault injection checks the explicit route flag, pending exceptions and
disabled-proxy reset. App `UdpProxyPolicyTest` exercises Tor precedence, external
UDP selection, proxy bypass, explicit Tor UDP exceptions and local DNS forwarding.
These local fixtures do not establish a VPN or validate a third-party proxy server.
Relay input handles at most eight receive attempts per readiness event, sharing
one input buffer across the batch. Invalid and truncated frames consume that
budget too. Remaining datagrams stay readable for the next level-triggered epoll
event. EAGAIN, EINTR and handled MTU errors end the batch; fatal receive errors,
DNS completion and output failures retain the existing close behavior and stop
further reads. No timers, worker threads or additional packet queues are added.
Two real-socket IPv4/IPv6 regressions cover ten-datagram bursts, ordering, empty
payloads, independent output checksums, the eight-attempt limit for valid and
malformed frames, truncation followed by a valid reply, transient errors mid-batch,
fatal receive/output failures and stale events. They exercise both buffer-reuse
modes and verify socket/allocation balance. The burst regression fails against
the previous single-datagram receive path.

Proxy failures identify the failed operation and retain numeric socket errors.
Failure diagnostics share one one-second monotonic budget per native context,
across flows, owners and causes. The first failure is logged immediately; further
failures in that window only increment a saturating counter. The next allowed
failure log contains its current cause and the number of intervening failures
suppressed (reported as a lower bound if the counter saturates). Intervening causes
are not retained. The count is reported only when another failure occurs, with no
timer, background work or allocation. Suppressed failures still send the existing
bounded ICMP feedback and perform normal cleanup. Capacity-limit messages retain
their separate budget. Invalid clock readings bypass throttling; overflow cannot
create an indefinite window. Disabled ERROR logging skips the limiter as well.
Two IPv4/IPv6 regressions cover repeated admission failures, suppressed real
handshake rejection with unchanged feedback/cleanup, the 999/1000 ms boundary,
sharing between owners and causes, suppression counts, clock recovery and counter
saturation. They check errno preservation and socket/allocation balance. Existing
diagnostic-specific fixtures advance a deterministic clock between independent
cases so each cause remains observable. The burst regression fails against the
previous unbounded logger.
Method selection, username/password rejection and UDP ASSOCIATE replies include
their protocol status codes; unsupported UDP ASSOCIATE is reported explicitly.
A rejection followed immediately by control closure is read before handling EOF.
When reset/error readiness accompanies a buffered handshake reply, complete
rejections retain their SOCKS status. Incomplete replies retain the socket error;
successful replies cannot advance negotiation or send queued datagrams after a
known reset. This uses bounded nonblocking reads only on the failure path.
Each failed association reports once, including failure while draining its queue.
Opening failures also return ICMP feedback for the original tunnel packet, using
the existing shared rate limit (burst 20, then one per 100 ms). Association-limit
warnings are limited to once per second per context, without polling or timers.
Known permission, refusal and network failures produce the corresponding ICMP
unreachable code; failures without a suitable ICMP equivalent use host/no-route
unreachable.

Relay MTU errors keep both sockets and the association usable. UDP error queues
are enabled only on the selected relay socket and drained at most eight entries
per event. MTU feedback subtracts the relay's outer IP/UDP and SOCKS headers, then
adds the original IP header (including options/extensions) and UDP header. Mapped
IPv4 relay addresses use an IPv4 socket so framing and MTU accounting agree with
the actual wire protocol. Only a matching SOCKS frame and bounded original-payload
prefix can produce feedback for an asynchronous error. Synchronous EMSGSIZE can
also use a known connected-socket route MTU when queued metadata is unavailable.
The existing independent ICMP MTU rate budget applies.

Missing, malformed, uncorrelated or unusable MTUs are consumed without guessing a
size or closing the association. Translated IPv6 limits below 1280 are omitted;
this does not implement fragmentation or a new path-MTU probing mechanism. These
changes introduce no timers, background work or additional proxy allocations.
Successful sends make no MTU queries; the direct UDP/ICMP error paths are unchanged.

Regressions check all defined nonzero UDP ASSOCIATE reply codes and an unassigned
code, rejection followed by closure, authentication rejection, synchronous and
asynchronous control failures, relay socket/receive errors, single-report cleanup,
and bounded admission feedback and logging. Error replies quote the original
IPv4/IPv6 packet, and socket/allocation balances are checked after failures.
Combined readable/reset events cover complete and split rejections, truncated
replies, method/authentication rejection, and successful replies with a pending
error, including a success prefix read before reset.
MTU regressions cover send, receive and epoll errors for both IP families and
cross-family relays, mapped relay addresses, IP options/extensions, missing and
malformed metadata, quote mismatch, queue-drain bounds, independent checksums,
and successful forwarding after errors. A real IPv6 socket size limit with
fragmentation disabled produces a kernel EMSGSIZE; feedback is checked if the
kernel exposes a usable MTU, and smaller datagrams must still pass. This local
test does not establish end-to-end PMTU discovery through an external proxy.

Exact TCP, UDP and ICMP flow lookups use a fixed 1,024-bucket index alongside the
cleanup list, with one additional link per record and no index allocations.
Tests cover both address families, ports and echo IDs, IPv4 union padding,
unaligned query addresses, newest-duplicate ordering, stopped ICMP filtering,
closed/blocked flow lookup, policy removal, expiry, blocked-record reuse,
eviction, collisions, 2,560-record churn, teardown and context reuse. Exact UID
restoration uses the same index; oldest-blocked-flow selection still uses the cleanup list.
TCP queues enforce a 256 KiB payload budget and a 1024-segment metadata limit per
session. Tests cover receive-window boundaries, sequence wraparound, and shorter
or longer retransmissions after partial sends, including forwarding through a real socket.
Each segment and its payload share one allocation. A tail pointer allows sorted
appends without walking the queue; out-of-order insertion still follows sequence
order. Growing a retransmission replaces its whole allocation, preserving accepted
bytes, partial-send offsets, PSH and links. Both allocations and the temporary
node are charged until replacement completes. Tests count one allocation per
segment and linear total sequence comparisons for 1,024 appends across wraparound,
and check tail updates after growth, gap overlap/eviction, drain, cleanup and reuse.
Segment metadata shrinks from 20 to 16 bytes on ARMv7 and from 32 to 24 bytes on
ARM64, in addition to avoiding a second allocator header. The tail pointer fits
existing ARMv7 session padding and adds 8 bytes per session record on ARM64.
Missing-head packets can displace the furthest unacknowledged data at either queue
limit, including with a zero window. Regressions verify allocation-failure recovery,
overlapping bytes, bounded queues, and delivery of evicted tails after retransmission.
The context also bounds requested retained TCP allocations to 16 MiB: ordinary
queue payloads and segment structs share 14 MiB, gap recovery and DNS requests
may use a further 1 MiB, and DNS response frames have a separate 1 MiB pool.
Queue nodes are limited to 16,384 plus 512 for progress. These aggregate limits
include temporary replacement allocations and the actual capacity of filtered
DNS frames. Allocator overhead, session records, scratch buffers and kernel socket
buffers are outside this limit. Existing per-session caps still apply.
Pressure tests saturate the byte and node pools across connections, check rollback
on allocation failure, pause DNS without bypassing filtering, and verify that
memory releases reopen idle flows. Queue and DNS-response release generations
are independent. Only flows blocked by shared queue memory retry their receive
capacity on a queue release; socket-blocked flows recover through epoll without
extra capacity queries. Event-loop regressions check a single rescan after cleanup
for waiters in the released pool, no memory-driven rescan without waiters or for
the other pool, and no writable or hangup spin during a DNS memory wait.
Recovery adds one 8-byte generation counter per context; the wait flag fits
existing session padding on ARMv7 and ARM64. It adds no allocations or timers.
IPv4/IPv6 recovery tests cover window scales 0, 7 and 14, including a partial
memory release too small to advertise a nonzero window and a later release that
resumes delivery. Shared capacity below one scaled window unit stays blocked.
Combined-pressure cases control the socket-capacity samples while forwarding real
local stream data. A positive socket allowance smaller than one scaled unit can
advertise a whole unit when retained storage can hold it. The final window is
rounded down after the per-flow and aggregate memory limits, keeping blocked
windows and recovery decisions consistent with the wire without polling timers.
Ten TCP shutdown cases use real local socket pairs to verify IPv4/IPv6 data
after upstream EOF, app-first and simultaneous close, FIN behind a sequence gap,
repeated FIN, data queued before EOF, timeout/reset cleanup, failed write shutdown,
and stored UID logging.
Lazy diagnostic cases count address conversions on IPv4/IPv6 TCP and UDP paths:
disabled logs skip their arguments and normal packet/session diagnostics, enabled
errors retain addresses and the original TCP state, and usage accounting still
receives its destination. Address formatting is cached only within a call and
preserves errno; no persistent session cache or allocation is added.
Legacy UID lookup uses the same cached address formatter. With INFO diagnostics
disabled, successful proc lookups and cache hits skip both address conversions;
other diagnostics format addresses only when their level is enabled. INFO cache-hit
logging still receives the original addresses, including IPv4's IPv6-table probe.
An IPv4/IPv6 TCP/UDP regression counts zero conversions for normal and root owners,
cache hits, missing/malformed rows and IPv4 fallback after an IPv6 proc-open error,
while checking resolved owners, cache reuse and resource balance.
The same focused regression can run with INFO logging enabled to check unchanged
address text and exactly two conversions per lookup, including cache hits. Restore
the default ERROR level before running the full suite; disabled-log regressions
expect that default.
The native event loop owns two lazy scratch buffers: one shared by sequential
TUN/socket reads and one for packet construction. Capacity grows only when needed
(at least the MTU), and both buffers are freed on stop or fatal polling failure.
TCP queues and buffered DNS frames retain independent storage. Standalone helpers
without a buffer scope retain their allocate/free behavior.
Buffer-reuse cases cover failed allocation/growth, retries and EOF, IPv4/IPv6 TCP,
UDP and ICMP replies, queued TCP data surviving input reuse, DNS filtering and
partial frames, maximum UDP packet construction, and cleanup after loop exit.
Large UDP construction uses a local sink because some device kernels cannot
allocate a maximum-size Unix datagram; smaller replies exercise real socket pairs.
UDP lookup cases count exact flow searches, UID lookups and policy callbacks.
Non-DNS packets reuse one packet-local result for capacity, UID, policy and
forwarding checks, including a completed lookup that found no session. IPv4/IPv6
cases distinguish protocol, family, ports and addresses, and preserve active,
finishing, closed and blocked flows. DNS shares its actual flow lookup with
forwarding and resolves ownership/checks policy on every request in both modes.
An existing DNS flow must not bypass policy checks. The lookup is never
stored beyond the packet or reused across event-loop iterations.
TCP backpressure uses socket writability for queued, contiguous app data and TUN
readiness for sequence gaps. Nonblocking sends retain partial writes and retry on
EAGAIN without a periodic buffer-space poll. Closed app windows schedule probes
after 1 second, doubling to a 60-second cap; app ACKs can reopen reads immediately.
The event loop reuses unchanged TCP monitoring decisions until a packet/socket
event, a relevant memory release or a probe deadline requires reevaluation.
Buffered DNS output continues to drain on each event batch. Probe timestamps
already stored in the flow supply deadlines; two flags fit existing ARM session
padding, adding no per-session allocation or timer. The count and cleanup list
traversals remain. A 64-flow regression counts one monitor call per changed flow
after the initial pass, and deadline tests check that unrelated loops do not
restart or postpone probe backoff.
TCP cases exercise both families with full socket buffers, partial writes, probe
timing and ACK-driven recovery. A session case checks the earliest probe deadline
across flows and stop-pipe readiness using a controlled monotonic clock.
IPv4/IPv6 loopback TCP cases transfer a full send buffer, empty the native
queue and model zero send capacity independently of kernel ACK timing. Recovery
uses real socket capacity after draining the peer. They verify that writability remains
monitored until a window-update ACK is sent, further app data resumes, and writable
monitoring stops once the window reopens or app input has shut down.
Legacy UID proc-table cases cover native-word address decoding for IPv4/IPv6,
mixed-case hex, malformed and truncated fields, wildcard/duplicate match order,
cache growth failures, expiry and bounded replacement. Scans continue past malformed
rows and retain valid owner matches before or after them, including UID zero.
Malformed scans without a resolved match still report an error. Overlong physical
rows are discarded whole so continuations and partial UID fields cannot become
socket records. Cases cover both families and TCP/UDP, duplicate ordering, final
rows without a newline, overlong headers, disabled caching and cache allocation failure.
Cache timestamps use
64-bit `CLOCK_BOOTTIME` milliseconds for the cache's 30-second lifetime,
including device sleep. Clock-read failures bypass cache reads and updates while
retaining proc lookup. Tests check the real device clock, cross signed/unsigned
32-bit millisecond boundaries, verify exact expiry and clock-failure recovery,
and compare linear and indexed replacement using timestamps above 32 bits. The dedicated row parser
avoids `sscanf` and address byte-swapping. Cache allocation grows geometrically
up to 64 entries and then in blocks of 64, retaining at most 63 unused slots.
After 64 valid proc rows, caches with at least 64 entries use a temporary
1,024-bucket exact-key index, an oldest-entry heap ordered by timestamp and slot,
and a forward cursor for expired slots. This replaces repeated full-cache update
searches with expected constant-time key lookup and logarithmic heap updates.
The 26,632-byte workspace is allocated once per larger scan and freed at scan
completion, including scans containing malformed rows. Failed workspace allocation uses the linear fallback
for that scan. Small caches, short scans and cache-hit lookups allocate no workspace.
Differential tests compare IPv4/IPv6 updates against the prior linear policy,
including duplicate keys, expiry, timestamp ties, backward time, mixed protocols,
full-cache churn, growth failures and workspace cleanup. Wildcard lookup order
and proc-scan last-match behavior remain unchanged; cache matching remains linear.
The full-cache case checks that population needs at most 80 allocations for
4,096 entries rather than one allocation per entry.
Incoming IPv4 header checksums are always validated, including options and padding.
TCP, UDP, ICMPv4, and ICMPv6 checksums are validated before policy callbacks or session
creation. IPv4 UDP may omit its checksum; IPv6 UDP may not. IPv6 has no header checksum.
Ten IP cases use an independent byte-oriented checksum reference and cover odd/even
payload lengths, scalar/SIMD boundaries, corrupted payloads and pseudo-header addresses,
IPv6 extension lengths, source/segment routing destinations, Mobile IPv6 home addresses,
malformed options, and UDP's all-ones encoding for a calculated zero checksum.
Active IPv6 routing formats whose final destination is unknown are rejected explicitly.
The valid-input UDP/IPv4-options/IPv6-extension fixtures now carry complete checksums.
Eight DNS question-count cases cover RFC 9619 handling for standard QUERY messages:
UDP requests with more than one question receive a header-only FORMERR before any
upstream socket is opened; UDP replies with multiple questions are dropped, and TCP
replies reset the stream. Zero-question messages and other opcodes retain their existing
forwarding behavior. TCP responses retain at most one length-prefixed DNS frame per
session (65,537 bytes maximum, allocated to its declared size). Every complete frame is
inspected before forwarding, including coalesced messages and split headers/bodies.
Rewriting updates the TCP DNS length prefix. Output respects the app window and MSS;
pending output resumes during event-loop monitoring when the app window reopens,
independently of upstream socket writability. Each monitor pass sends at most TCP_YIELD
packets, with a short poll deadline if writable-to-app output remains. Twelve TCP cases
cover domain/HTTPS filtering and callbacks across coalesced and byte-split replies,
maximum-size frames, window pressure, allocation/output failures, partial EOF, timeout,
and tunnel teardown. The backpressure case fills the upstream send buffer, reopens the
app window through an actual TCP ACK, and verifies progress across monitor passes while
epoll reports no upstream readiness. All release the retained frame through normal TCP cleanup.
TCP queue accounting is checked against an independent list traversal after gap
recovery, overlap eviction, allocation failures, partial sends, retransmission
growth and cleanup. Capacity sampling cases count `SO_SNDBUF` and `SIOCOUTQ`
queries: a read batch shares one sample, a successful write refreshes it, and a
new event observes changed socket capacity. Samples live on the event-loop stack;
queue totals add three integers per session without allocating extra buffers.
These cases use real `fcntl(F_GETFD)` checks to verify that the retained socket
stays open after EOF and is actually closed after completion or error cleanup.
EOF disables upstream reads while app data continues to drain. App FIN shuts
down the write direction only after preceding bytes are forwarded; both closed
directions release the socket, with existing close timeouts covering incomplete shutdown.
JNI callback tests inject each class, object, string, UTF, and field-lookup failure,
verify reference cleanup and no calls with pending exceptions, and retry successfully.
Library-load tests fail each class lookup and global-reference allocation, check
local/global reference cleanup, preserve the pending exception, and retry successfully.
TCP, UDP, and ICMP destination tests inspect complete IPv4/IPv6 socket addresses,
including redirects. The test build poisons uninitialized automatic variables so
missing initialization is detected reliably.
Six TCP connection-failure cases verify IPv4/IPv6 resets for immediate network-unreachable,
host-unreachable, and connection-refused errors, including SYN sequence wraparound.
They check reset flags, addresses, ports, acknowledgment numbers, descriptor closure,
and release of SYN payloads and session records. Temporary connect errors and local
setup failures remain retryable without a reset, including when errno is stale.
The test build disables function inlining and preserves symbol interposition so allocation failure injection also
intercepts calls within the source that defines the allocation helpers.
The C fixtures live in `src/main/cpp`; JUnit entry points live in
`src/androidTest/java`. Fixtures compile separately and follow the production
source they exercise:

| Production source | Native fixture | JUnit class |
| --- | --- | --- |
| `invizible.c` | `invizible_tests.c`, `invizible_jni_tests.c` | `InvizibleTest` |
| `util.c` | `util_tests.c` | `UtilTest` |
| `session.c` | `session_tests.c` | `SessionTest` |
| `ip.c` | `ip_tests.c` | `IpTest` |
| `tcp.c` | `tcp_tests.c` | `TcpTest` |
| `udp.c` | `udp_tests.c` | `UdpTest` |
| `icmp.c` | `icmp_tests.c` | `IcmpTest` |
| `dns.c` | `dns_tests.c` | `DnsTest` |
| `dhcp.c` | `dhcp_tests.c` | `DhcpTest` |

`test_support.c/.h` holds shared spies, state, and packet helpers;
`NativeTestSupport` provides the shared Java bridge and serializes native calls.
The comparison across protocols remains in `compatibility_tests.c` and
`NativeBaselineComparisonTest`. The former combined resource case is split into
individual socket, file, DHCP, queued-data, and shutdown tests, so JUnit reports
each failure against its source. Existing assertions and scenarios are retained.
The IP cases also inject initial allocation and resize failures into the UID cache,
check deduplication and refresh, verify its 4,096-entry cap, and preserve IPv4/IPv6
and TCP/UDP lookup behavior. A TCP case checks that closing frees queued payloads
immediately while retaining the metadata needed for late packets and usage accounting.
Six event-loop cases intercept polling and advance a test clock to verify idle
UDP/TCP cleanup deadlines, closing-state transitions, earliest-deadline selection,
and eventual release of session records without waiting minutes on the phone.
Three timeout-range cases check ICMP, UDP and TCP sessions with future timestamps:
polling stays capped at one hour, including values that would wrap when narrowed
to a 32-bit int on devices with 64-bit time_t. ARMv7 exercises representable
timestamps near the 32-bit time_t limit.
Three descriptor-limit cases inject ordinary, tiny, very large and unlimited
`RLIMIT_NOFILE` values and a failed `getrlimit()` call. They verify that the event
loop passes the expected positive, capped session limit to timeout scaling
without changing the device's real resource limits.
Four monotonic-clock cases inject failures before the first sample, during TCP
probe monitoring, throughout event-loop maintenance and just before polling.
`get_ms()` returns -1 on failure. Callers retain probe timestamps/backoff, retry
within 100 ms and keep wall-clock session cleanup running; recovery resumes the
original deadlines and monitor caching. A utility case also checks wide integer
millisecond conversion, a valid zero timestamp and the real device clock.
Three churn cases verify the shared 1,024-record closed TCP/UDP cache limit across
repeated bursts, preserving active and blocked flows, closing sockets, freeing
queued TCP data, and accounting usage before eviction. Cleanup keeps the most
recently created closed records; normal TCP/UDP expiration deadlines still apply.
Three UDP cases verify the independent 1,024-record blocked-flow cap, IPv4/IPv6
eviction without disturbing active sessions, and reuse of repeated blocked DNS flows.

Three additional Android JUnit classes exercise JNI callers:

- `NativeTunnelTest` runs twelve lifecycle tests against the production Java owner
  with controllable workers. These cover initialization/configuration order,
  shutdown timeouts, interruption, service replacement, delayed cleanup,
  configuration rejection, and restart after a worker exits. The interleaving
  cases also cover retired prepared commands, atomic interface creation/start,
  bounded replacement attempts during cleanup, and delayed cleanup after takeover.
- `NativeTunnelRetryTest` runs eight cleanup-triggered retry tests. These cover
  replacement and reload after a shutdown timeout, cancellation by queued commands
  or service retirement, superseded requests, and protection of a newer VPN owner.
  `NativeTunnelTestBackend` supplies the controlled workers shared by these classes.
- `Socks5SettingsTest` runs eight tests comparing the production JNI preflight
  check with the setters through the device's real JNI implementation. It covers
  byte limits for ASCII, multibyte characters, supplementary characters, embedded
  NUL, addresses, null fields, and disabled settings.

Gradle stages the production `NativeTunnel.java` as a generated test source;
there is no separately maintained copy of the owner. Five real-JNI exception and
exit-reason tests supplement the lifecycle and settings tests. The allocation-failure
case runs on a Java worker with the production Exception catch, checks that no
Error escapes, and verifies that the native exit callback receives the failure reason.
Eight additional live proc tests open local TCP, UDP and ICMP ping sockets, then
read the real `/proc/net/{tcp,tcp6,udp,udp6,icmp,icmp6}` tables under the test app's
UID. They check socket ownership, cache reuse without reopening the table, the
public IPv6-first UID lookup and IPv4 fallback, and IPv4-mapped TCP/UDP sockets.
If an older kernel has no `icmp6` table, that case verifies a clean lookup miss
without opening a file or allocating cache storage instead of binding a socket.
ICMP sockets use connect/autobind without sending packets, supporting older app
policies that reject explicit ping-socket bind calls.
They send no packets and require no firewall exceptions. These cases run on
Android 6-9; Android 10+ skips them because app access to `/proc/net` is restricted.
Six `MemoryProfileTest` cases exercise the production `PROFILE_MEMORY` tracker in
a separate native library, with raw allocator and mutex fault injection. They
cover first-record and table-growth failures, payload allocation and resize
failures, release before first use, errno preservation, lock failure/retry, and
concurrent first use and churn. Tracker storage failure frees the record table
and disables tracking until the library is unloaded; application allocations
continue normally. An empty tracker releases its record table. The test library
exports only its test entry point to avoid replacing the ordinary suite's JNI.
UID restoration also checks unaligned IPv4 addresses with their high bits set
for TCP, UDP and ICMP, including source and destination mismatches.
IPv4/IPv6 TCP and UDP cases require exact source/destination ports and addresses,
reject closed/disconnected flows and unknown owners, and do not fall back past
the newest exact record. TCP SYN restoration also requires the original sequence
number, preventing UID reuse across successive connections with the same tuple.
ICMP restoration uses the newest eligible indexed record rather than skipping an
unknown owner for an older UID. TCP/UDP/ICMP handler cases check that a resolved
UID, including UID zero, fills only an unknown live owner and that failed lookups
or conflicting UIDs do not replace a known owner. TCP updates require the same SYN
sequence number; stale/disconnected records do not acquire a new owner.
When a retransmitted SYN resolves an unknown TCP owner, the existing connection
also applies the packet's policy decision and verifies its route and Tor isolation.
Denied owners, changed routes/endpoints, isolation changes and unavailable peer
information reset the old socket and release queued data. Matching allowed routes
keep the socket without repeating the UID lookup or policy callback. IPv4/IPv6
integration cases cover LISTEN, SYN_RECV and ESTABLISHED, JNI/proc lookups, UID zero,
direct/Tor/proxy/redirect routes, stale events, handshake completion and data delivery.
Malformed SYN combinations, changed initial sequences, and disconnected/closed
sessions cannot fill an unknown owner.
At or above session capacity, valid SYN retransmissions for an exact live socket
with the original sequence still resolve ownership and enforce policy without
creating a session or socket. The route/isolation matrix runs below, at and above
the limit for both families and JNI/proc lookups, including reset cleanup and
continued data delivery. Capacity boundary cases preserve known/root owners and
allow unknown owners when policy permits; new flows, changed tuples/sequences,
closed/socketless records and malformed SYN flags/header lengths remain dropped
before lookup and policy callbacks.
Successful lookups also fill unknown live ICMP and UDP DNS owners before policy
handling, even when the current packet is denied. Retired DNS records retain the
newly learned owner for their earlier traffic. ICMP cases cover both families and
lookup paths, UID zero, known-owner preservation, failed subsequent lookups, and
stopped, disconnected or mismatched sessions. Synthetic ICMPv6 proc tables do not
depend on the device kernel exposing `/proc/net/icmp6`; live proc tests still use
the real device's table availability.
At session capacity, exact live ICMP flows still resolve ownership, check policy,
and forward without creating a session or socket. IPv4/IPv6 cases exercise both
lookup paths at and above the limit, UID zero, known/unknown owners and denial.
New, stopped, disconnected, and mismatched flows remain blocked by the limit.
Outgoing sends are captured; replies traverse real local sockets with restored IDs,
and allocation/socket balances are checked after each case.
Logging preserves the caller's `errno` even when the log backend changes it or
returns an error. The utility regression also checks disabled logging and direct
logger calls, with unchanged formatted output.
A packet timestamp regression injects `gettimeofday()` failure, checks the
whole-second `time()` fallback and zero timestamp if both reads fail, and verifies
that packet fields, JNI reference cleanup and subsequent recovery remain intact.
Run with `-PnativeJniProfiling=true` to also compile the optional `PROFILE_JNI`
paths and inject failures in profiling's start/end samples. Invalid timing
samples are skipped without changing packet creation. This option can be combined
with `nativeSanitizers` and `nativeBaseline`.
TCP connect-error logs omit the repeated target for direct connections and retain
the actual target for other routes. An IPv4/IPv6 regression checks direct and
same-family/cross-family redirect errors, preserved error details, socket cleanup,
and skipped target-address formatting for direct failures.
Legacy IPv4 UID lookup falls back after IPv6 proc open or parse errors, while
successful mapped IPv6 lookups (including UID zero) retain priority. TCP and UDP
regressions cover these cases, an empty IPv6 table, and failure of both tables.
JNI UID lookup exceptions discard the callback result and return an unknown UID.
Regression cases cover apparent UID zero, a positive UID, and an unknown UID,
checking reference cleanup and a successful retry after each exception.
Active non-DNS UDP flows with unknown owners retry UID lookup on outgoing packets,
at most three times, with one-, two-, and four-second delays. Idle flows schedule
no wake-ups; known, inactive, and disconnected flows do not retry. Clock failures
disable further retries for that flow. Each lookup retry triggers policy checking,
including a failed lookup that leaves the owner unknown.
Unchanged direct or redirected routes keep their socket and source port; denied
flows and changed routes retire the old socket, using a new socket when allowed.
Unknown-owner replacements and active/blocked transitions retain their retry count
and absolute deadline, so socket replacement cannot restart the three-attempt budget.
Retired records stay
alive for normal cleanup, and queued socket events for them are ignored.
IPv4/IPv6 regressions exercise proc and JNI lookup paths, retry spacing and budget,
UID zero, allow/deny policy, same-family and cross-family redirects, stale events,
clock failures, and allocation/socket balance.
Non-DNS sessions retain their binary forwarding endpoint separately from the
original flow key. Second and third packets keep using it without more UID or
policy lookups, even after the temporary policy result changes. DNS retains its
per-request routing behavior.
DNS lookup failures can restore the UID from an exact live session before policy
and forwarding. IPv4/IPv6 UDP and TCP regressions cover proc and JNI lookup paths,
UID zero, fresh lookup precedence, denied policy, missing/mismatched/unknown or
disconnected/closed records, and TCP SYN sequence reuse. DNS policy and session
limits remain covered with forwarding enabled and disabled.
Unknown-owner blocked non-DNS UDP records use the same bounded, packet-driven
UID retries as active flows. Each retry triggers policy reevaluation; denied
owners remain cached as blocked, while allowed owners can create a socket using
the current route. A full active-session table defers recovery without consuming
the retry budget. Known-owner blocks never use this recovery path.
Regressions cover both address families and lookup paths, UID zero, retry and
clock limits, policy and routing decisions, capacity, and socket/allocation failure
cleanup followed by successful retry.
TCP flows with unknown owners retry lookup on valid in-order ACK/data and FIN/ACK packets in
ESTABLISHED, CLOSE_WAIT, FIN_WAIT1 and FIN_WAIT2, with the same three-attempt backoff
and no idle wake-ups. ACKs may range from the last accepted acknowledgement through the latest
transmitted sequence, using wrap-safe comparisons. Recovery rechecks
policy and retains an allowed socket only when its route and redirect endpoint
match. Denied flows, changed routes, and Tor UID isolation reset the connection,
release queued data, and ignore stale socket events. IPv4/IPv6 cases cover JNI and
legacy proc lookup, UID zero, retry initialization and clock failure, finite
budgets, packet validation, route changes, and data forwarding after recovery.
Additional cases cover partial ACKs at the range endpoints and interior,
wraparound, half-closed data forwarding, policy denial and route changes, bounded
failed retries, stale/future ACKs, invalid states, and data beyond an app FIN.
App-first half-close cases reach CLOSE_WAIT through an actual FIN and local socket
write shutdown, receive upstream data, and recover ownership on a pure partial ACK.
They check both IP families, JNI/proc lookups, UID zero, continued upstream delivery,
policy denial, route changes, stale events, and the finite failed-lookup budget.
FIN/ACK recovery occurs before queuing the final payload or processing shutdown,
and passes the FIN flag to policy. Cases cover pure FIN and FIN with final data in
ESTABLISHED and both FIN_WAIT states, sequence wraparound, known/root owners,
failed lookups, the retry deadline/budget, policy denial, route changes and Tor
isolation. Allowed flows deliver the final bytes and half-close or finish normally;
rejected routes release queued data and ignore stale events. A FIN without ACK,
stale sequence, conflicting FIN position, or an already acknowledged app FIN
cannot trigger recovery. Tests use real local sockets and verify resource balance.
UDP DNS checks ownership and policy on every request, independently of forwarding.
DNS lookups continue to use the legacy proc cache; failed lookups can restore an
exact live owner. Denying an active flow retires its socket registration and ignores
queued events, preventing pending replies from bypassing policy. Allowed blocked
flows can reopen only when an active session slot is available. IPv4/IPv6 cases
exercise JNI/proc lookup, root and unknown owners, immediate repeated requests,
allow/deny policy, direct/redirected destinations, full tables, and blocked recovery.
TCP DNS SYNs also check policy for root-owned flows when forwarding is disabled.
Blocked DNS flows follow policy for unknown owners when lookup fails: an allowed
flow can reopen with an unknown UID when capacity is available. Continued denial
preserves the stored owner of an exact blocked tuple; eviction for a different
tuple does not inherit that owner. Recovery cases cover repeated failed lookups,
allow/deny decisions for unknown owners, capacity limits, UID zero, and subsequent
resolved-owner denial/recovery in both modes and lookup paths.
When an allowed blocked DNS flow cannot reopen because the active-session table
is full, a successful lookup fills its unknown stored owner before returning.
Known metadata is preserved while reopening waits. Capacity regressions cover
UID zero and ordinary owners, both IP families, lookup paths and forwarding modes,
and full/overfull tables without opening a socket. Subsequent failed lookups without
recent destination evidence still
reach policy as unknown, preserve metadata on denial, and can reopen an unknown
active flow when policy permits it and capacity becomes available.
Unknown-owner policy regressions cover TCP, UDP, DNS and ICMP in both IP families,
including failed JNI lookups, empty proc tables and proc access errors. UDP owner
retries reevaluate policy even when lookup fails; an allowed blocked flow can
reopen with an unknown owner, while continued denial preserves its retry budget.
Policy may explicitly allow direct DNS even when forwarding rules are configured;
the native UDP handler honors that result instead of applying a second UID-based
restriction. Malformed packets, unsupported protocols and resource limits retain
their independent checks.
UDP route-retry cases cover unchanged binary endpoints with different IPv6 text,
IPv6 loopback normalization, port/family changes, active/blocked transitions, and
no further owner/policy/clock queries after the shared retry budget is exhausted.
Same-destination UID fallback uses per-context arrays of 256 confirmed
observations and 64 exact discarded-endpoint guards (about 15 KiB plus small
metadata). It matches IP family,
source IP, destination IP and destination port across TCP and UDP; source ports may differ.
Successful Android/proc lookups add or refresh observations before policy and
socket creation, including later authoritative TCP/UDP recovery. Validated app
traffic on a live session with a confirmed owner also refreshes evidence, at most
once per second per session. A per-session slot hint makes an existing-owner
refresh constant work even when other connections interleave updates. Before use,
the hint must be within the live cache and match UID, protocol, address family,
source/destination IP and destination port; expired or replaced entries fall back
to the normal scan, which supplies a new hint. Hits update the newest-write marker
and retain every conflicting owner and loss guard. Session creation/reuse clears
the hint; clock failures invalidate it. The 16-bit hint fits existing structure
padding on ARMv7, ARM64 and x86_64, adding no session allocation size or timers.
Within each TUN batch (at most ten packets), activity refreshes share a lazily
sampled boot-clock timestamp only to skip already throttled updates. Every actual
evidence write and inference still reads the current clock. A slow callback or
suspend can defer a refresh until the next batch but cannot extend stale evidence.
The batch timestamp lives on the event loop's stack; one borrowed context pointer
is cleared before leaving the batch, including read-error and stop paths. No
allocation, timer or idle wake-up is added. The IP regression checks one clock
read for ten repeated refreshes, fresh inference/writes after a long pause,
batch boundaries, standalone calls, conflicts, and clock failure/backwards time
for both families/transports. Event-loop buffer-cleanup tests also check that the
borrowed pointer is cleared on normal and failed reads.
The IP regression checks a full interleaved cache with two endpoint comparisons
per hit, every key mismatch, unset/out-of-range hints, expiry, cache reset and slot
reuse, clock failures/backwards time, conflict retention and resource balance for
both families/transports. TCP requires a current sequence and an ACK within
the acknowledged/sent range, with valid data/FIN bounds; rejected packets and
queue failures do not refresh evidence. Activity-only validation is skipped for
unknown and inferred TCP owners, which cannot seed evidence. The TCP regression
checks that their ACK handling and ownership stay unchanged without those extra
sequence comparisons. Confirmed TCP traffic also skips activity-only validation
when the existing batch timestamp already throttles its refresh. The same inline
predicate is shared with the refresh function, without added clock reads or state.
TCP cases check unchanged ACK handling with no activity sequence comparisons or
clock reads while throttled, normal validation at the one-second boundary, and
missing/invalid/backward samples and first use. A future ACK is still rejected by
normal TCP processing while activity is throttled. UID recovery still performs its own packet validation; an
owner confirmed by recovery can refresh activity in the same packet. UDP refreshes after successful direct
sends or acceptance into the bounded SOCKS queue, excluding overflow and failed
sends. Connection
completion does not remove observations. DNS hostname inference is not included.
Each observation expires five seconds after its latest confirmation or eligible activity, including device
sleep, using `CLOCK_BOOTTIME`. Overflow deadlines use the same clock. Different UIDs
for the same destination remain separate records; inference succeeds only when
all recent matches agree on an app UID. Root, system and the VPN process participate
in conflict detection but cannot themselves be inferred. Guessed session owners
never add observations, and inference never refreshes expiry. Inactive sessions
cannot keep evidence alive. Activity adds at most one boot-clock read per eligible
packet, with throttled checks sharing reads within a TUN batch, and a timestamp
per session, without new owner lookups, allocations, timers or
wake-ups. Existing sessions keep their UID after inference evidence expires.
TCP/UDP activity regressions cover both families, throttling, idle expiration,
cross-protocol inference, conflicting confirmed owners, inferred/unknown owners,
root evidence, invalid packets, send/queue failures, half-closed streams, and
clock failure/backwards recovery; SOCKS round trips check queue admission versus
overflow. Resource accounting remains balanced.
Cross-protocol matches include conflicting and excluded owners. Records retain
their protocol and independent expiry, so refreshing UDP evidence cannot extend
an older TCP observation. Regression cases cover sharing in both
directions, four-second-old evidence, exact five-second expiry, cross-protocol
conflicts and excluded owners, and unchanged source/address/port restrictions.
Packet/policy cases exercise both transports as the confirmed source with IPv4/IPv6,
JNI/proc lookups, DNS forwarding modes and allowed/denied policy outcomes.
Inference compares candidates with the process UID saved during native initialization,
without another `getuid()` call; a regression verifies exclusion uses that saved UID.
The fixed array uses linear scans of populated entries, without hash buckets,
allocations, timers, sleeps, extra platform lookups or an empty-cache clock read.
One per-context slot index remembers the last authoritative write. Repeated
observations for that same key and UID refresh it directly; misses retain the
ordinary scan. Other UIDs remain separate observations for conflict detection.
The remembered slot also has the latest expiry. Once it expires, reads or writes
reset the populated count, discarded guards and overflow fallback without clearing array storage.
This avoids scanning stale entries after idle periods; stale storage is outside
the populated range and cannot supply evidence. Clock failures and cleanup still
clear the complete cache.
Expired entries are reused first. Evicting a recent observation retains its exact
endpoint and original expiry in the bounded guard array. Only that endpoint's
inference pauses; unrelated retained endpoints remain usable. TCP/UDP share these
guards, and domain inference also rejects discarded endpoints mapped to the same
hostname, including cross-family relationships and DNS learned after eviction.
Guards are matched by full addresses, source and destination port, without hashes.
Refreshing a retained observation does not extend a discarded observation's lifetime.
If all 64 guard slots remain live and another distinct endpoint must be discarded,
a conservative global fallback lasts until the untracked observation's original
expiry. Existing guards are never overwritten to admit another live guard.
Unknown traffic continues through the configured policy.
Overflow regressions cover unrelated exact-IP and domain continuity, conflicting
owners, cross-family/cross-protocol relationships, late DNS mappings, independent
expiry, guard saturation and expired-slot reuse. Reload preserves guard deadlines;
teardown and idle expiry clear them. No allocations, polling or extra owner queries
are added to packet processing.
Clock failures/backwards reads invalidate the array; cleanup clears it and other
VPN contexts cannot use its contents. This is heuristic attribution, not proof of
ownership: unobserved apps can share a destination with the confirmed app.
A packet-local UID/provenance value passes by value to TCP/UDP handlers. Session
provenance prevents a guess from becoming exact confirmed restoration, and keeps
the existing bounded traffic-driven recovery enabled. Authoritative recovery
clears provenance and reevaluates policy, routing and Tor isolation before further
forwarding. A guess cannot downgrade a confirmed blocked UDP record's owner.
Failed UDP recovery retains the flow's provisional owner for policy and routing;
observation expiry limits new inference without interrupting that flow. IPv4/IPv6
regressions using JNI and legacy proc failures exercise every retry deadline,
including after expiry, with unknown owners denied. They verify policy UID,
forwarding calls, socket continuity, bounded retries and resource cleanup.
Thirteen additional regressions cover exact matching and non-refreshing inference,
independent conflict expiry, excluded owners, original-expiry overflow, clocks,
context isolation/cleanup, both families and owner APIs, denied observations,
DNS forwarding modes, inferred session creation/reuse and TCP/UDP authoritative
recovery including policy, route changes, isolation and resource balance.
Suspend coverage advances boot time while holding monotonic time still, checking
exact observation expiry, original overflow deadlines and fresh evidence after
waking for both address families and TCP/UDP. Retry timers retain their existing clock.
Optimization cases count endpoint comparisons in a full cache: 64 repeated writes
to the last slot require 128 comparisons, rather than 32,768. The test APK disables
builtin `memcmp` expansion to count these calls; production build flags are unchanged.
Cases also cover a refresh found by the normal scan becoming the newest write,
independent conflict expiry, overflow deadlines and count resets on idle reads
and writes while retaining the unused array contents.
Exact-restoration and blocked-metadata fixtures explicitly isolate independent
scenarios from recent destination observations; the fallback has separate tests.
Failed-restoration errors are emitted after the destination fallback, avoiding
an error for a packet whose owner was successfully inferred.
Domain UID fallback runs only when exact-IP inference has no matching owner;
exact-IP conflicts, excluded owners and applicable owner-loss guards do not fall
through to it. It uses passive DNS history and recent confirmed ownership, not
the DNS socket's UID. Inferred traffic never seeds ownership evidence, and an
inferred owner still passes through normal policy and TCP/UDP recovery handling.

Each VPN context holds up to 512 exact hostname/address mappings and 256 DNS
loss guards, alongside 256 ownership observations and 64 owner-loss guards.
Ownership evidence lasts five seconds and is shared across TCP/UDP. Positive DNS
answers retain historical hostname/address associations for 15 minutes using
`CLOCK_BOOTTIME`, independently of their wire TTL. Both the known and unknown
destination mappings must remain within that history window. Only another
observed positive DNS answer refreshes DNS history; confirmed session activity
or an authoritative UID lookup refreshes ownership. Zero TTL at an address or
CNAME revokes its matching history immediately. DNS answer freshness is not
stored or used to resolve names.

Only complete, successful, unfiltered standard A/AAAA responses supply mappings.
The parser validates the whole response before publishing evidence, normalizes
ASCII hostname case, rejects binary labels as inference keys, and follows up to
eight CNAME hops regardless of record order. It ignores unrelated answer owners
and sends no additional DNS queries. Duplicate family/IP pairs share a slot in
the 128-answer buffer, with the shortest address/CNAME TTL taking precedence,
including zero. Parser-normalized batches skip the cache writer's duplicate
check; the general writer still honors zero-TTL duplicates in either order.

More than 128 distinct matching pairs publish no mappings. After validating the
response, the parser rescans its answers and retains loss evidence for every
matching address, including those beyond the buffer. The same buffer supplies
batches of at most 128 discarded answers, with one boot-clock read per batch.
Zero-TTL answers still revoke resident history. Response bytes remain unchanged.

Evicting a retained DNS mapping records its exact hostname, address and original
history deadline. Applicable hostname or destination guards reject domain
inference; unrelated cached domains remain usable. When all 256 DNS guard slots
are live, existing guards and mappings are preserved, affected resident keys
receive local incomplete-evidence deadlines, and admission of new mapping keys
pauses until untracked evidence expires. Existing keys may refresh without
erasing guards. Each loss retains its 15-minute deadline; further losses can
prolong restrictions. DNS pressure does not disable exact-IP inference. The
separate owner-guard overflow can suppress all inference until its untracked
five-second evidence expires.

For each live hostname mapped to the unknown destination, domain inference
requires recent confirmed ownership evidence for the same app UID. Destination
ports must match; same-family evidence must also match source IP, while
cross-family evidence is scoped to the VPN context. All matching hostnames must
agree. A hostname without usable ownership evidence, conflicting or excluded
owners, or an applicable DNS/owner loss guard leaves the UID unknown. Root,
system and the VPN process participate in conflict detection but cannot be
inferred. Expired/revoked mappings supply no ownership association, although
their live incomplete-evidence guards still apply.

The implementation uses bounded arrays without packet-time allocations, timers,
extra wake-ups, DNS transactions or Java/JNI additions. Mapping updates validate
the last matched slot and its successor before falling back to a full scan.
Exact refreshes retain their keys and guard deadlines. Revocation and paused
admission skip insertion bookkeeping; admission is checked per answer because
earlier losses in the batch may pause it. Writers stop tracking the oldest entry
after finding a reusable slot but continue looking for an exact match.

Domain inference scans owners only for the candidate hostname's live mappings.
Destination loss guards are checked once, after finding a usable mapping and
before scanning its owners. Hostname guards share the mapping traversal, and no
UID is returned before all applicable evidence is checked. Worst-case work is
bounded by mappings times owner records, plus per-hostname mapping/guard scans.
Confirmed flows and successful exact-IP inference avoid these domain scans.
Reload retains both caches and their original deadlines; clock failure,
backward reads and teardown clear them. DNS hidden from the VPN cannot supply
mappings. Attribution remains heuristic: unobserved apps may share destinations,
and longer history can increase ambiguity or misattribution risk.

The IP, DNS, TCP/UDP activity and session regressions cover:

- IPv4/IPv6, cross-family and cross-protocol evidence, Android/legacy owner APIs,
  allowed/denied policy, provisional provenance and authoritative recovery.
- Shared hostnames with agreeing, missing, expired, conflicting or excluded
  owners; source/port restrictions, exact-IP priority and context isolation.
- Historical DNS reuse, the exact 15-minute and five-second boundaries, partial
  refresh, zero-TTL revocation, reload retention and failed/backward clocks.
- Duplicate addresses below/at the 128-pair limit, mixed families, reordered
  aliases, malformed/truncated/filtered/failed replies, and oversized responses
  spanning multiple discarded-answer batches without publishing partial mappings.
- Capacity eviction, original guard deadlines, selective losses, saturation,
  admission pauses, exact refresh/revocation while paused and boundary recovery.
- Full-key slot-hint validation, invalid/reused hints, wraparound, reset, earlier
  free slots followed by exact matches, and complete cache-state equivalence
  against ordinary scans.
- Bounded work with full caches and unrelated mappings/losses, including 256
  hostnames sharing one destination. That saturated-cache regression allows at
  most 655,360 address comparisons; ordered eight-address refreshes use at most
  sixteen comparisons, and 514 discarded answer records use at most five clock reads.
- Unchanged packet bytes, policy and resource balance, and absence of temporary
  UID/capacity diagnostic output.

The full run contains 368 tests plus the optional comparison test. Inference
failures retain the existing `Packet uid can not be restored` message.

Locally generated ICMP errors share a per-context token bucket across IPv4/IPv6
and flows: a burst of 20, replenished by one token per 100 monotonic milliseconds.
MTU errors have an independent bucket with the same limits so unreachable floods
cannot starve path-MTU feedback. Echo replies bypass the limiter. Invalid packets
do not consume tokens; permitted attempts consume a token even if output fails.
Suppression happens before message construction, checksum work or output allocation,
with no timers or extra wake-ups. Clock-read failures suppress errors without
refilling, and context cleanup resets both budgets. The ICMP regression covers
both families, shared burst limits, fractional refill, idle refill caps, backward
and failed clocks, cleanup/reuse, independent MTU feedback, echo forwarding,
error-queue draining and allocation/socket balance.
Validation on 2026-11-20 passed all 23 ICMP cases and the full suite on Android 10
ARMv7 with ASan/UBSan and HEAD comparison: 303 passed, eight expected proc skips.
The non-sanitized API 23 build also succeeded for ARMv7, ARM64 and x86_64;
the rate-limit change has not yet been run on Android 6 hardware.

Destination-unreachable errors now contain the original tunnel packet prefix,
family-specific type/code and a checksum over the full ICMP message (including
the IPv6 pseudo-header). Immediate UDP blocks/retries and blocked TCP requests
quote the current packet, bounded so the complete error fits in 576 bytes for
IPv4 or 1280 bytes for IPv6. Async UDP errors retain the latest successfully sent
packet's first 112 bytes inside existing session storage: no per-flow allocation
or increase to `ng_session` size on ARMv7/ARM64. Redirected flows quote the original
application endpoints. If extension headers push the UDP header past that bound,
the async quote is invalidated and no unidentifiable error is emitted. SO_ERROR
does not identify which datagram failed, so the fallback quotes the latest sent
datagram of that flow.
Async TCP failures retain their TCP reset without a redundant unquoted ICMP packet.
Three ICMP regressions cover blocked-flow bytes/checksums, injected UDP socket
errors, input-buffer reuse, direct/redirected endpoints, IPv4 options, IPv6
extensions, quote limits, malformed short packets, multicast suppression and
allocation failure. A TCP case verifies socket failures produce a reset with no
additional unquoted ICMP. Resource balance is checked across these paths.
Outgoing ping requests require IPv4/ICMP type 8 or IPv6/ICMPv6 type 128,
with code zero. Other types, nonzero codes and mismatched family/protocol pairs
are rejected after the minimum-length check, before checksum work, owner lookup,
session lookup or policy. Direct ICMP handling and UID restoration share the same
type/code validator; valid echo requests retain checksum, policy and capacity checks.
Two additional ICMP/IP cases cover opposite-family echo types, nonzero codes,
echo replies, router solicitations, unreachable messages and unknown types. They
assert no JNI/proc owner lookups, policy callbacks, forwarding or resource creation
for rejected traffic, including at session capacity. Existing-owner restoration
also rejects malformed requests and mismatched protocols.
ICMP session creation closes its socket and frees the unregistered session when
epoll registration fails, before changing the packet or sending it upstream.
An IPv4/IPv6 regression uses real failing epoll calls repeatedly, verifies empty
session indexes, unchanged packets, no sends and balanced resources, then checks
successful registration and echo reply delivery through real epoll/local sockets.
Successful ICMP fixtures use a pollable local UDP socket as the ping-socket
surrogate; outgoing traffic remains captured, without external network access or
a dependency on kernel ping-socket permissions.
UDP and ping sockets now request IP_RECVERR/IPV6_RECVERR. Queued upstream errors
produce port, host, network or administratively prohibited unreachables, or TTL
exceeded replies. EMSGSIZE produces IPv4 fragmentation-needed/IPv6 Packet Too Big
with the kernel's MTU and keeps the session/socket open for smaller retries.
The reported MTU includes any original IP options/extension headers removed by
socket forwarding. Ping retains the original request prefix before rewriting its
identifier, also inside existing session storage. Error queues are drained only
on error events, receive errors or synchronous EMSGSIZE, at most eight entries per invocation;
remaining entries keep EPOLLERR ready. No extra timers or per-flow allocations
are introduced. TCP retains its existing reset handling.
Four additional ICMP cases cover both families and protocols, MTU/TTL/unreachable
bytes and checksums, smaller retries on the same socket, IP options/extensions,
malformed/truncated ancillary data, mismatched payloads, zero/missing MTUs,
bounded draining and resource balance. Real IPv4/IPv6 loopback UDP sockets verify
kernel error-queue delivery. MTU errors use controlled kernel-metadata injection;
these tests do not establish end-to-end PMTU discovery over an external network.
When available, queued payload prefixes (and ping sequence numbers) are checked
against the retained request. Empty/identical payloads cannot uniquely identify
older datagrams; only the latest bounded quote is retained. Long extension headers
can still prevent an asynchronous reply. Cross-family redirects omit MTU replies
because copying the upstream MTU would describe a different packet format.
Unsupported RECVERR options retain SO_ERROR fallback; that fallback cannot supply
a reliable MTU or distinguish TTL expiry. Such EMSGSIZE errors keep the flow alive
without inventing an MTU. No additional DNS or ICMP traffic is sent upstream.
An additional IPv4/IPv6 UDP/ping regression injects receive errors after an EPOLLIN
snapshot while a real local reply remains readable. It verifies MTU bytes/checksums,
the unchanged session/socket and subsequent reply delivery, including when MTU
metadata is missing. Fatal queued errors still close the flow; ordinary network
errors without queued metadata use the retained quote. Transient EAGAIN does not
drain errors, logging cannot change the saved errno decision, and resources balance
after every case. Receive-error buffers are released through the normal cleanup path.
Routine ping forwarding, normal echo replies, session creation and idle cleanup
log at DEBUG. Kernel-rewritten echo IDs do not turn normal replies into warnings.
Unexpected reply types/codes are dropped with WARN diagnostics; generated ICMP
errors and socket/packet failures retain WARN/ERROR diagnostics. The existing lazy
logging gate avoids address formatting when the selected log level suppresses
these messages. Logging priorities do not alter packet bytes.
Ping replies use recvmsg so MSG_TRUNC is detected before any ID or checksum rewrite.
Only complete IPv4 echo replies (type 0) and IPv6 echo replies (type 129), with
code zero and at least eight bytes, are forwarded. The socket limits include the
ICMP header: 65,515 bytes for IPv4 and 65,535 bytes for IPv6 without jumbograms.
Truncated, short and unsupported replies are dropped without stopping the session.
Two additional ICMP regressions cover wrong-family replies, echo requests received
as replies, error/control/unknown types, nonzero codes, maximum and adjacent lengths,
and valid replies after rejection. Real local datagram sockets exercise truncation
and recovery. Maximum-size receives use controlled callbacks to avoid large
contiguous socket-buffer allocations on old kernels; complete output packets are
checked byte-for-byte with independent checksums through a local stream socket.
Both buffer-reuse modes verify allocation/socket balance. Existing receive-error
regressions also exercise recvmsg, preserving MTU recovery and fatal-error handling.
Two real ping-socket regressions send echo requests to IPv4 127.0.0.1 and IPv6 ::1
through handle_icmp, wait with real epoll, peek at the kernel reply, then forward
it through check_icmp_socket to a local tunnel surrogate. They verify the bare
ICMP reply format, the kernel-assigned identifier and restoration of app ID zero,
sequence/payload preservation, reversed IP addresses and independent checksums.
Each family covers both buffer modes, repeated requests on the same socket,
8/9/40/1400-byte messages and allocation/socket balance after cleanup; the IPv6
40-byte case includes a Hop-by-Hop header in the tunnel request. Ping socket
creation, sendto and recvmsg are real; VPN protect remains a test stub, so this
checks local kernel interoperability rather than VPN routing or external reachability.
Loopback permission/kernel failures fail visibly rather than silently skipping.
On 2026-11-20, both cases and the full suite passed on Android 10 ARMv7 with
ASan/UBSan and HEAD comparison: 305 passed, eight expected proc skips. The API 23
build succeeded for ARMv7, ARM64 and x86_64; these new round-trip cases have not
yet been run on Android 6 hardware.

Android 6/API 23 compatibility uses the existing non-sanitized test configuration
(`-PnativeSanitizers=false`); sanitizer builds require API 27. The receive path uses
recvmsg, msghdr and MSG_TRUNC already provided by Android 6, with no newer platform
API requirement. Compatibility validation on 2026-11-20 built API 23 libraries for
ARMv7, ARM64 and x86_64 (confirmed in their ELF Android notes), then ran the full
suite on the connected Android 10 ARMv7 device: 302 passed and eight expected proc
skips. These device runs do not establish coverage of every vendor kernel.
The connected Meizu M5 Note subsequently passed the full 310-test suite on
Android 7.0 ARM64, with no skips, using the non-sanitized API 23 build and HEAD
baseline. All 22 ICMP cases passed, including real IPv4/IPv6 UDP error-queue
delivery, reply type/code rejection, maximum-size/truncation handling, buffer
reuse, receive-side MTU recovery and epoll-registration failure cleanup.
Initial loopback UDP sends returned EPERM on this phone; both families passed
on retry before the full run. The loopback fixtures report the IP family and
send errno where needed to distinguish environment restrictions from
packet-handling failures. A Mi 4 running Android 6.0.1 ARMv7 also passed the full
310-test suite with no skips, using the same non-sanitized API 23 build and HEAD
baseline. All 22 ICMP cases passed, including real IPv4/IPv6 UDP error-queue
delivery. Initial loopback sends on this phone also returned EPERM; both real
UDP cases passed on retry before the full run.
TCP packet fingerprint fixtures pin the initial sequence before the handshake;
other process-wide random-generator users cannot change comparison results.

A START or RELOAD that times out waiting for the previous worker registers one
retry. It waits for that worker to exit and native cleanup to finish, then posts
the original command back to the VPN handler. A newer command, service destruction,
or VPN permission revocation cancels the pending retry. Ordinary configuration
and startup errors do not trigger this retry.

RELOAD keeps the same context's bounded UID observations and DNS mappings while
closing all session sockets and releasing session/queue storage. Cleanup retains
the caches in place without copies, allocations, refreshed timestamps or extended
expiry. Conflicting UID observations and DNS/observation overflow guards survive
alongside positive evidence. Normal STOP, service replacement/destruction and
failed native startup discard the caches. Startup's redundant cleanup and delayed
same-owner reload cleanup preserve them; a timed-out full STOP remembers that its
eventual cleanup must discard them even if another START arrives.
Session regressions call the JNI cleanup entry point with both preservation modes
for IPv4/IPv6, checking socket/allocation balance, direct/domain inference, original
expiry, conflicts and overflow metadata. NativeTunnel tests cover normal reload,
full stop/destruction and both reload/full-stop timeout paths. The handler timeout
regression also verifies that caches survive the retried production RELOAD path.
An app instrumentation case initializes a real native context, invokes both
boolean JNI cleanup modes through the VM, then destroys it without opening a VPN.

For example, run just the TCP tests with:

```sh
./gradlew :native-tests:connectedDebugAndroidTest --configure-on-demand \
  -Pandroid.testInstrumentationRunnerArguments.class=pan.alexander.tordnscrypt.nativetests.TcpTest
```

Native assertions report their file, line, and condition
as JUnit failures. Restart instrumentation after a native assertion failure:
that interrupted case may still own resources.

To run the same tests with AddressSanitizer and UndefinedBehaviorSanitizer:

```sh
./gradlew :native-tests:connectedDebugAndroidTest --configure-on-demand \
  -PnativeSanitizers=true
```

This mode requires API 27+ and packages the NDK's ASan runtime and `wrap.sh` into
the test APK. The JUnit setup also verifies native sanitizer instrumentation is
enabled. LeakSanitizer is disabled on Android; allocation, socket, file, and JNI
string balances are checked explicitly by the regression cases. The sanitizer
runtime staging currently supports the Linux x86-64 SDK host.

To compare valid-input behavior with a committed Git revision:

```sh
./gradlew :native-tests:connectedDebugAndroidTest --configure-on-demand \
  -PnativeBaseline=HEAD -PnativeSanitizers=true
```

`NativeBaselineComparisonTest` exports the selected revision's native sources
under the ignored build directory and builds them into a separate test library.
It compares deterministic packet fingerprints, DNS callbacks, counters, and
session transitions across 17 scenarios. The baseline must have a compatible
native API. Repaired DHCP construction, IP options/extensions, malformed inputs,
and over-limit JNI strings are excluded from this comparison because their
behavior intentionally changed; the current-code tests cover them separately.
Without `nativeBaseline`, this one comparison test is skipped.

The tests use real local TCP streams and UDP loopback datagrams. The initial UDP
probe retries for up to two minutes to allow firewall approval. VPN output is
captured through pipes, and JNI policy callbacks use test implementations. ARM
runs production SIMD checksums; x86-64 uses the fixture's scalar checksum to
avoid the bundled NEON emulation's different alignment requirements. These tests
do not establish a VPN interface or launch the Android service lifecycle. The
ownership tests exercise lifecycle coordination through controlled Java workers.
Only the dedicated test APK contains the fixtures and test dependencies.

The app also has five handler integration regressions in
`tests/handler/src/androidTest/java/pan/alexander/tordnscrypt/vpn/service/ServiceVPNHandlerTest.java`
(relative to `tordnscrypt/`). They compile the actual `ServiceVPNHandler` and use
an Android `HandlerThread` to exercise its command queue, timeout catch, retry
dispatch, and reload ordering. Controlled native workers and overrides for VPN
and root operations avoid establishing a VPN or changing iptables. The cases
cover START after previous-owner cleanup, RELOAD after timeout with exactly one
tethering block/unblock, cancellation as soon as a delayed STOP is queued, and
a newer START superseding a waiting RELOAD, and terminal startup failure
notification. VPN command completion leaves garbage-collection scheduling to
Android; descriptor and native worker cleanup remain explicit. Run them with
the app's matching debug variant, for example:

```sh
./gradlew :tordnscrypt:connectedFdroidArmv7aDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=pan.alexander.tordnscrypt.vpn.service.ServiceVPNHandlerTest
```

Both app build files register `tests/handler/src/androidTest/java` as an
`androidTest` source directory; the checkout ignores the default `src/androidTest`.
These app tests are separate from the `:native-tests` suite above. Select the
appropriate app build/signing configuration for your checkout when running them.
The test APK requests both optional framework test libraries: `android.test.runner`
provides mock classes on older Android releases, while `android.test.mock` supplies
them on newer releases. These declarations do not affect the production APK.

`pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractorTest`
covers direct connectivity probes. Each round tries at most one IPv4 destination,
then one IPv6 destination if IPv4 fails or is absent, and stops on success. Network
DNS addresses precede configured fallbacks within each family; duplicates are
removed and completely failed rounds rotate through each family's candidates.
Root mode retains IPv4-only probing. Network-provided IPv6 DNS can participate;
the external-proxy HTTP check retains its existing behavior.
Controlled repository failures cover false results, connection errors, timeouts,
single-family networks, rotation, cancellation, and successful fallback without
an intermediate offline notification. Both failed attempts return to the existing
outer retry/backoff path. Tests use isolated preferences and make no external
network requests; they do not establish LTE battery savings or carrier reachability.
The Tor connectivity probe resolves only A records: a successful A response must
not be discarded because a subsequent AAAA lookup fails. Regressions model that
AAAA timeout, verify successful listener notification with IPv6 lookup disabled,
and retain offline notification for an empty A result. This affects only the
connectivity probe; normal dual-family DNS resolution and Tor's underlying IPv6
connections remain supported.

`InstalledAppsRepository` shares immutable UID/package/names, system/Internet
permission, disabled/archived and profile metadata across VPN/root rules, name
storage and app-selection screens. Domain/data layers have no Android or screen
dependencies; `AndroidInstalledAppsDataSource` handles discovery, invalidation,
scope and policy reconciliation. `Rule` uses current routing preferences, and
name storage reuses cached display names, including shared-UID formatting.

Consumers receive dependencies through injection; tests supply inventory
dependencies explicitly. Screens use `InstalledAppMapper`
on workers to create independent mutable rows without icons, then apply them on
the main thread.
`InstalledAppMapper` handles both mapping directions at the Android boundary;
sharing it with discovery and policy reconciliation avoids a separate screen mapper.
`ApplicationData` contains Android types, so domain/data classes remain independent
of that screen model and its mapper.
Screen progress handlers receive repository callbacks without implementing the
discovery manager's listener interface. Incomplete scans skip metadata comparison
and leave the cached revision unchanged.
Manifest notification receivers inject before handling and retain no-arg
construction; dynamic registrations obtain fresh receivers from a provider,
sharing the singleton policy. No policy/inventory component getters are needed.
Package/profile events, permission grants and policy changes invalidate through
the injected repository. Icon loaders read the same repository generation; both
operations delegate to the data source without scanning or requesting reloads.
`ModulesReceiver` receives its lazy repository through its constructor; package
and profile test fixtures supply it explicitly.
The data source registers no process-lifetime observer. Regression coverage checks
shared invalidation across repository instances and unchanged scan/reload counts.

`RuleInventoryTest` covers reuse, expiry, concurrency, scope, reconciliation,
live discovery and receiver-free data-source construction.
`ModulesReceiverInventoryTest` checks package/profile/external-app filters,
registration-time invalidation, unregistration/re-registration and metadata-only
invalidation without rule reloads in VPN, root and proxy modes.
Its fixture invokes both inventory registration helpers and sets the common
receiver lifecycle flag so cleanup is exercised without registering network callbacks.
`InstalledAppTest` checks immutable collections, metadata equality and mapping;
`InstalledAppNamesStorageTest` checks lazy lookup, name reuse and incomplete-scan
recovery. Refresh tests verify worker mapping, cached display and preserved edits.
`ModulesReceiverFirewallNotificationTest` covers receiver creation, re-registration,
failure cleanup, broadcast filters, the disabled guard and manifest injection.
`InstalledAppsTest` exercises profile discovery and shared-UID merging into the
destination inventory without temporary per-package maps. Permission discovery
continues to assume Internet access when package metadata cannot be read.
Per-package metadata/ownership exceptions use available fallbacks or skip that
package without invalidating enumeration or skipping later packages. Profile
failures retain discovered rows and allow other profiles to proceed. Failed
profile-list discovery falls back to the current profile; a successful local
package query recovers from a rejected cross-profile query. Concrete failures include package/UID/profile context in
logcat; each scan reports app/skipped counts, failed profiles and completeness.
Repository diagnostics also identify empty results and scope/version changes.
Missing metadata does not prove uninstall: policy verifies omitted packages,
including siblings of a still-visible shared UID, before removing saved selections.
If verification fails, absent UIDs or a visible known sibling preserve previous
ownership; a disjoint replacement does not inherit the old owner's selections.
Regression fixtures cover repeated vendor-style label/metadata failures,
restricted profiles, confirmed removal, alternating shared-UID failures and
retained ownership/selections.
App-selection refreshes and saves consult the same confirmed shared-UID ownership
when old and current rows contain different siblings, preserving pending UID-based
edits without accepting an unrelated replacement. Ownership fallback never
overwrites a package positively observed at another UID. Caller-level regressions
cover edits during refresh, saving older rows after cache refresh, and new-app
policy after a package changes UID while ownership verification fails.
VPN bypass selections remain package-keyed but are displayed and edited across
confirmed shared-UID siblings. Deselecting a refreshed sibling removes the saved
group's bypass keys while retaining unrelated selections; selecting an older row
uses the current inventory's package. Regressions cover one or multiple bypassed
siblings and exclude packages positively observed at another UID.
Firewall rows use the same owner-group lookup for their bypass indicator,
including progress rows. Refresh coverage checks that a missing sibling does not
hide an active bypass and that a package moving to another UID stops bypassing
its former group.
Boolean owner checks stop at the first match without allocating package sets;
only bypass removal collects all matching keys. Full Tor-app refreshes merge
selections once, while progress rows initialize them from the saved baseline.
Incomplete firewall refreshes that retain a complete displayed inventory skip
mapping the unused result into presentation models.
The data-source contract declares scan interruption explicitly. Repository
coverage verifies interrupt-flag restoration, cache preservation and retry after
an interrupted scan.
Discovery returns unselected rows without icons; selection and visible-row icon
loading belong to consumers. Firewall-only synthetic entries are appended through
`getFirewallApplications()` rather than discovery-builder options.

Firewall allowlists are still selected from current preferences on every reload.
Package events, including updates that do not reload the VPN, and receiver
registration invalidate the inventory. While the module service runs,
`ModulesReceiver` also invalidates component changes, external-app availability and
profile membership changes without reloading rules. When services stop, inventory
broadcast listening stops as well. Registration invalidates events missed while
stopped; background reads expire complete metadata after 24 hours without a timer.
Foreground screens display a
compatible complete snapshot immediately, then refresh on each actual screen entry;
rotation retains the list without starting another scan. Concurrent requests share
one scan, and cached reads do not wait for enumeration. Failed/incomplete refreshes
merge into a compatible reconciled cache from the same scope and invalidation
version. Observed UIDs replace cached rows, and cached identities positively
observed at another UID are discarded. A nonempty stable result is usable,
cacheable and editable even without an earlier complete scan. Missing apps are
not inferred to be uninstalled merely because discovery failed to return them.
Empty results without a compatible cache clear sampled progress. Changes to the
inventory generation or discovery scope discard that attempt and rescan after a
short interruptible pause, without publishing an incomplete intermediate result.
Concurrent consumers share the retry; cached display reads remain nonblocking.
Retries release the policy lock between attempts and stop on interruption or
cancellation. Coroutine inventory readers use interruptible calls. Regressions
cover changes during enumeration/final validation, latest-attempt metadata,
shared retries, and cancellation without stale publication. Cancelled results do
not authorize saving; firewall row clicks are rejected before changing adapter state,
and Tor/proxy switches and chips stay disabled on sampled progress rows. Final
inventory publication re-enables those controls, including unchanged rows.
Focused adapter tests cover progress-to-editable transitions. Tor/proxy refresh fixtures pass
inventory completeness explicitly to the same method used by production callers. Inventory publication
notifies visible app-selection screens to consume the new cache without another
scan. Pending edits survive updates to other apps. If a removed or replaced owner
has pending edits, the entire pending batch is discarded and rows are refreshed
from saved preferences; no firewall save prompt or Tor/proxy saved toast is emitted
for that batch. Save paths also consume a newer revision under the policy lock to
cover notifications not yet delivered. Publication regressions cover mixed edits,
changes to unedited rows, and the final save check. Delayed cache results cannot
replace a newer publication. Tor/proxy initial-cache callbacks also skip an
already displayed revision, preserving edits made after an equal-revision
publication. A queued-callback regression checks both that callback and the
subsequent unchanged scan result. Unversioned failures are checked against the revision
at scan start, preserving ordinary empty-result handling without clearing a newer
published list. Bypass edit detection uses the displayed owner's saved state even
when the package has moved to another UID. Regressions reproduce delayed cache
mapping, an interrupted scan completing after publication, and bypass deselection
followed by a UID change. Progress callbacks queued
before completion cannot repopulate the final list. Tor/proxy and firewall
regressions check final-list replacement and empty-result handling. Only changed
metadata or selection flags republish rows; successful refreshes reload visible
icons independently so icon-only changes do not rebuild the list. Selection merging compares
the resulting flags and metadata before constructing a replacement row, avoiding
temporary row allocations and Tor package-set copies for unchanged entries.
Regressions cover row reuse, metadata changes, and independent saved firewall
selection changes without metadata updates.
Rule-building consumers retain compatible, reconciled cached metadata after an
empty failed scan, filtering out confirmed UID ownership replacements. This
fallback neither publishes a new inventory nor renews its expiry, so later calls
retry discovery. Foreground refreshes still receive empty incomplete results.
Regressions cover cache reuse, foreground failure visibility, retry/recovery,
confirmed replacements, and rejecting a cache from another discovery scope.
Cached reads reuse one immutable exported snapshot per scan, without copying the
app list again. Regressions verify immutability and preservation of earlier results
after a refresh. Local-only scans skip label loading for excluded uninstalled
candidates; archived entries and cross-profile candidates retain their discovery
paths. Saving refreshes the inventory and checks completeness under the same
policy lock before writing selections.
Internet-permission results are collected from current-profile candidates before
foreign-profile discovery and reused within that scan. Foreign-only apps retain
the permissive metadata fallback without querying another profile through the
current package manager. Temporary results, including failed-query fallbacks, are
cleared at scan completion. Regressions cover reversed profile/discovery order,
permission denial, duplicate discovery, and fresh permissions on a later scan.
On API 24 and later, profile
availability/unlock events also invalidate without restarting the VPN; those
actions are neither registered nor handled on API 23. Profile membership, multi-user support,
root availability, cross-profile permission and locale are checked on each read.
An asynchronous cross-profile permission grant therefore refreshes the next read.
Complete inventories are cached with multiple visible profiles as well. The same
24-hour fallback applies when another profile's package broadcasts are unavailable;
foreground entry still refreshes immediately. Profile, permission and locale changes
make incompatible snapshots unavailable. Synthetic kernel/root/native-system
identities remain part of the shared metadata when actual apps were discovered.
If discovery returns no actual apps, built-in entries are not appended: the fresh
result stays empty and incomplete for diagnostics. Regressions cover empty package
queries, results containing only InviZible itself, query failures, and retaining
built-in entries alongside successfully discovered apps. Every empty snapshot is
incomplete, including when verified replacements remove the last cached row.
Confirmed stale UID selections are still cleared; empty snapshots disable editing
and saving, clear stale displayed rows, and do not suppress the next scan.
Stable nonempty partial discovery results can seed the cache or merge with a
compatible cached inventory. The resulting inventory reconciles membership while
retaining omitted cached owners when a package still owns that UID or the
ownership lookup is inconclusive. Null/empty results and lookup exceptions retain
cached rows and selections, including archived apps. A nonempty owner list with
no matching cached package confirms replacement: the stale row is discarded
before publication and loses its old UID selections, including when no rows remain
in that profile. Regressions cover omitted replacements, shared-UID survivors,
null/empty and denied ownership lookups, and removal of the last replaced row.
Complete scans share a package/UID
baseline with install/uninstall broadcasts. Added/removed owners reconcile existing
new-app defaults and stale UID rules, then request the existing rule-update path;
name/icon-only changes do not reload VPN. The first scan seeds the baseline without
treating every installed app as new. Ownership is tracked separately per profile,
including identical package names in different profiles. Hidden-profile owners
remain available for later UID-reuse checks, while main-profile changes still
reconcile when another profile disappears or discovery scope changes. Newly visible
profiles seed their existing owners without applying new-app defaults to all apps.
Shared-UID survivors keep their policy, while UID reuse does not inherit removed
owners' permissions. Screens merge unsaved edits with current policy and save only
actual edits, preserving undisplayed rules and rejecting edits for replaced owners.
Rule readers wait for reconciliation, while cached display reads stay non-blocking.
Scan publication/reconciliation, package-policy callbacks and invalidation share a
commit lock. The generation is checked after final scope validation under that lock;
package callbacks also invalidate it, so they cannot be overwritten by an older scan.
Regressions cover invalidation during final validation, a concurrent package callback
waiting for commit, profile disappearance plus main-profile changes, and ownership
recovery after a hidden profile returns.
`InstalledAppsPolicyTest` and `FirewallInventoryRefreshTest` cover those cases,
cached-first editing, unchanged/failed refreshes and rotation/entry scheduling.
Only the declared `INTERACT_ACROSS_USERS` permission is checked; no new permission
is requested. Invalidation during a scan
leaves that scan's version stale for the next read; failures and empty manager
results are retried. The shared cache lives with the process and adds no packet work,
timer or periodic scan. Cases cover preference changes, mutable result isolation,
cache lifetime, lazy invalidation, scan races/failures, scope changes, multi-profile
reuse (including a work-profile context),
cross-profile expiry and refresh, incomplete snapshots, package/profile
dispatch and scope-dependent reuse of a real installed-app enumeration. Device package-manager
broadcast delivery and actual profile creation/unlock are not simulated by these tests.
The real-inventory case reports visible profiles, cross-user permission, scan
completeness and application counts per user under the `InventoryDeviceTest` tag.
It retries empty or invalidated snapshots; partial usable snapshots can be cached even if no foreign UID was
returned. Optional runner arguments `inventoryProbeUser` and
`inventoryProbePackage` probe UID-to-package visibility for a package known in
the current profile; results are diagnostic because private-profile access can
be denied by the device. These probes do not change permissions or profile state.
Inventory fixtures and per-user counters use API 23-compatible map lookups,
without Java collection APIs that require a newer Android runtime.

Tor/proxy and firewall rows contain no drawables. Firewall retains its NTP, AGPS
and connectivity-check synthetic entries. `AppIconLoader` loads installed-resource
icons off the main thread only for attached rows, renders them at the existing
60 dp Tor/proxy or 40 dp firewall display size and uses a 1 MiB bitmap LRU cache per adapter. Package and UID
identify each icon; inventory invalidation discards cached generations. An
invalidation during an in-flight load requests a fresh icon for that still-visible
row. Refreshing the same package/UID retains its displayed icon until the new
icon is ready; rebinding to a different app immediately replaces it with a placeholder.
Profile metadata/launcher icons and the legacy local-package fallback remain supported;
synthetic or unavailable packages use the default icon. There is no disk cache.
Detaching/recycling a row cancels its request and clears its drawable; destroying
the view closes the loader and releases its cache. Late results cannot overwrite
a recycled row or a closed screen. `AppIconLoaderTest` covers background loading,
reuse, profile-separated keys, refresh without placeholder flicker, invalidation,
late results, closure, fallback and
real installed/default icons. Inventory cases cover reuse in both directions
between screens and VPN rules, metadata/name isolation, incomplete scans and
singleton injection. App-refresh and sorting regressions retain selection/state
coverage; actual cross-profile icon access needs an appropriate device/profile.
Mixed concurrent screen/VPN reads perform one scan. Controlled receiver tests
verify the service-scoped filters and invalidation; they do not establish actual
cross-profile broadcast delivery on every device. An already-open app-selection
screen may retain metadata while services are stopped; reopening refreshes it.
The icon loader also verifies LRU eviction under memory pressure.
`FirewallIconsTest` and `TorAppsIconsTest` open the real firewall and app-selection screens and waits for all
attached rows' thumbnails after scrolling and activity recreation, including
before optional screenshots. Runner argument
`captureAppIcons=true` writes screenshots to the isolated test app's cache directory.

`pan.alexander.tordnscrypt.utils.apps.InstalledAppsTest` exercises
the production package-query and profile-mapping helpers with Android framework
package-manager mocks. Authorized discovery explicitly requests `MATCH_ANY_USER`
(a system flag passed through the public query API), instead of relying on older
Android's implicit expansion of `MATCH_UNINSTALLED_PACKAGES`. A rejected query
falls back to local candidates without preventing caching when local discovery
succeeds. Per-package owner lookup exceptions do not invalidate the usable list. UID mapping uses the target user and the
source UID's app ID, skips the current profile and includes the parent profile
when called from a work profile. Cases cover work-only candidates, denied-query
recovery, system/secondary-profile UIDs, overflow, null/empty owners and partial
lookup failures. Framework mock stubs are compile-only test inputs from the SDK;
the test APK requests the optional framework mock library. Newer-Android query
behavior is modeled on older devices; modern-device validation remains necessary.
The API 33 query mock is isolated in an API-annotated class selected only on API 33+.

Discovery retains installed apps (including disabled and force-stopped apps) and,
on API 35+, packages explicitly marked archived. Retained uninstall data is not
treated as an archive merely because `FLAG_STOPPED` is set. Broad package queries
remain useful for identifying other-profile candidates, but excluded records do
not contribute local names, UI rows or VPN rules. Disabled and archived states
reach both app-list adapters through string resources. A shared UID is archived
only when all included members are archived; any enabled member prevents a
disabled label. Synthetic system identities remain available.
Other-profile metadata uses the profile-specific `LauncherApps` query on API 26+
when accessible. Its result is filtered by installation/archive state. If metadata
is unavailable, UID ownership must confirm the exact package before inclusion;
local archive/disabled flags are not copied to that profile. Such fallback rows
have no state label because the state is unknown. Optional metadata denial does
not invalidate a successful ownership fallback, including confirmed absence;
per-package ownership failures do not invalidate other discovered apps. A
`SecurityException` from an ownership query disables only further ownership
queries for that profile during the current scan. Profile metadata and independent
launcher enumeration still run, and the next scan retries ownership queries.
The first denial is logged per profile; the scan summary counts denials and
skipped ownership queries. Confirmed absence does not disable later queries.
Expected profile-metadata `NameNotFoundException` results are counted as
`profile_metadata_misses` in the scan summary instead of logged individually;
ownership fallback still runs. Unexpected metadata failures retain individual
diagnostics. `failed_processing` counts failed app operations, not missing apps.
Earlier bulk enumeration failures remain incomplete unless another successful
enumeration supplies a usable result. Older archive stubs without a
public archive marker cannot reliably receive an Archived label.
Current-profile permission queries for archived apps include `MATCH_ARCHIVED_PACKAGES`
on API 35+, preserving its 64-bit flag. Ordinary installed-app queries stay
unchanged. Unavailable permission metadata retains the app with the existing
assumed Internet-permission classification; it does not grant firewall access.
Each other profile is also queried once per scan with
`LauncherApps.getActivityList(null, profile)`. This supplements the candidates
with launchable work-only apps even without cross-user permission or a matching
main-profile installation. The returned application UID is used directly.
Multiple activities for one package are deduplicated, while different packages
sharing a UID still merge their names and state. Own-profile entries and records
with a UID belonging to a different profile are excluded. Launcher access denial
and unexpected service failures keep the other discovery results usable. Launcher enumeration adds no polling or permission.
It does not guarantee coverage of disabled,
non-launchable or hidden apps, so the existing candidate/ownership path remains.
`InstalledAppsTest` covers real discovery with controlled package-manager inputs:
uninstalled stopped records, disabled and force-stopped installed apps, shared-UID
merging in either order, profile ownership/state isolation, and API 35+ explicit
archive state. Metadata-denial regressions cover successful/absent ownership,
ownership-query denial and preservation of an earlier incomplete scan; these
cases require API 26+. Archive-specific cases skip on older devices. Refresh preserves
user selections while replacing rows whose archive/disabled state changed.
Ownership-denial regressions also cover per-profile isolation, continued launcher
discovery, next-scan recovery and successful lookup after confirmed absence.
Permission-query regressions cover archived apps with and without Internet
permission, unavailable archive metadata, and unchanged installed-app query flags.
App-list progress appears before the initial discovery worker starts. Tor/proxy
refreshes retain an already displayed list without flashing the progress bar;
the firewall keeps progress visible until its adapter commits the prepared rows,
including a genuinely empty final result. Regressions cover queued/cancelled
initial loading and adapter completion without scrolling and with empty results.
Re-enabling a loaded list with no matching filter results keeps progress hidden.
Sorting during a pending adapter update retains the submitted rows and reports
their completion, allowing the progress bar to finish.
Cold-list regressions feed successive discovery rows through Tor/proxy callbacks
and the firewall adapter, then check that RecyclerView invokes its insertion
animator for each row. Tor/proxy progress remains indeterminate and visible while
those sampled rows are read-only. These windowless fixtures verify animation
dispatch rather than rendered animation frames.
Direct-profile cases cover work-only packages with no cross-user grant, actual
UID/selection preservation, activity deduplication, shared UIDs, profile and
installation filtering, independent profile failures and earlier incomplete
scans. A real current-profile launcher query checks the public API path on the
connected device; controlled profile sources do not establish visibility into
an actual work profile or Secure Folder.
Name sorting in discovery and both app lists puts selected apps first regardless
of state, followed by unselected regular apps, disabled apps and archived apps.
Selected apps retain their existing flag priorities, followed by alphabetical
order without state subgroups. Unselected groups are alphabetical.
Discovery prioritizes active apps;
Tor/proxy lists prioritize VPN bypass (outside root mode), Tor selection and
direct UDP; the firewall prioritizes bypass outside root mode, newly installed apps and allowed
traffic. Firewall UID sorting uses the same selection and unselected-state
priorities, then orders by UID. Tor/proxy UID sorting retains its existing behavior.
`AppSortingTest` covers these groups, selection priorities, case-insensitive names
with equal selections, archived-state precedence, firewall UID state grouping
and unchanged Tor/proxy UID sorting. Both firewall comparators ignore bypass
flags in root mode, including for state grouping; VPN allowance counts as
selected only in root mode. Mode-specific tests cover both sorting methods.

Root permission requests target the app's own user. One request may be pending
per process; dispatch failure, queue eviction and shutdown release it for retry.
A private completion receiver checks the actual permission instead of trusting
command output. A verified grant invalidates the inventory, requests a rules
refresh if modules are running, and refreshes open app lists while preserving
unsaved selections. Receivers use the application context or unregister with
their UI owner. No polling or additional permission is introduced. A scan that
runs before a requested grant completes may cache the currently visible apps;
the grant's invalidation and refresh then adds newly accessible apps.

`CrossUserPermissionTest` covers concurrent requests, rejected/exceptional
dispatch, completion without a grant, retry, stale/duplicate callbacks and refresh
failure. `RootCommandsDispatchTest` checks dispatch feedback and completion
receiver parcel delivery, including command results, without starting a service. `RootExecutorQueueTest`
checks bounded queue overflow and shutdown release, including sends after closure,
without opening a root shell. `FirewallPermissionRefreshTest` exercises a real
inventory refresh and preservation of unsaved selections, followed by ViewModel
cleanup. Firewall refresh and cross-user grant fixtures retain their ViewModels
through `ViewModelProvider`, so clearing the store exercises lifecycle cleanup
without restricted `ViewModelStore.put` calls. Root queue fixtures use the named
`NULL_MARK` command mark. `AppsRefreshTest` checks that Tor/proxy list refresh preserves edits
held in a filtered list's backing collection. Refresh keeps the current list
editable and saveable until a complete replacement is published on the main
thread; partial refreshes merge newly observed rows with compatible cached rows,
keeping existing edits saveable.
Both app-list regressions interrupt real discovery at its scan lock to check
failure recovery. Firewall retains its save prompt during discovery, and Tor's
`onStop()` saves edited routing/direct-UDP/bypass selections during the blocked
scan and preserves them after failure. Settings changes are sent as a pending
Fragment Result so the firewall refreshes when its view starts again, even if
the app was backgrounded and the changes were saved before navigating back.
`AppsRefreshTest` checks deferred, one-time delivery after repeated stops.
`SettingsMenuTest` checks that app-list search disappears on returning, including
after activity recreation. App-list menu participation follows the displayed
fragment rather than a retained reference. Firewall baseline loading, progress
callbacks and list publication run on the main thread; only discovery runs on
the worker. Refresh does not reread or mutate the saved permission baseline.
Tests check baseline/progress thread ownership and preservation of that baseline
while save checks overlap a blocked refresh. These controlled tests do not establish
that a particular device's su manager will authorize the automatic grant; that
requires a rooted-device check.

`CrossUserPermissionDeviceTest` is an opt-in integration check for a rooted phone
with a running, accessible secondary profile. Use an isolated app whose application
ID ends in `.profilescopetest`, begin with `INTERACT_ACROSS_USERS` denied, and pass
`-Pandroid.testInstrumentationRunnerArguments.crossUserGrantProbe=true` together
with its class filter. Approve the isolated app's su request if prompted. The test
uses the production root service to grant only the declared permission, verifies
inventory invalidation and exactly one refresh notification, checks foreign UIDs
in the refreshed UI and VPN rules, and preserves an unsaved selection. It does
not start a VPN or the modules service. Older Android versions may already expose
foreign apps before the grant, so an increased app count is not required. The test
restores preferences and closes its root service; uninstall the isolated app after
the run to remove its permission. Without the opt-in argument, this case is skipped.

On Android 6–7, link-property callbacks compare a per-network snapshot before
requesting a reload. Identical callbacks and address reordering do not reload;
address/prefix/flag, route, interface, MTU and stacked-link changes still do.
DNS and NAT64 comparisons remain in place, and Android 8+ keeps its existing
reload behavior. Snapshots are copied only on change using the public Parcelable
API and removed on network loss; no polling or additional delayed work is added.
`ModulesReceiverLinkPropertiesTest` exercises the real callback in controlled
legacy and modern modes, intercepting VPN service requests. It covers duplicate
suppression, defensive snapshots, recovery changes, inactive-network filtering,
per-network isolation and loss/reconnect cleanup. NAT64 removal is modeled from
the previously recorded prefix. Synthetic networks use the public Parcelable
creator. Link-property constructors/mutators and the capabilities constructor
are accessed reflectively inside the fixture: these members exist on Android 6,
but were exposed in the public SDK only in Android 10/11. This avoids direct
references to newer SDK APIs without skipping the legacy tests or suppressing
API checks. Intent assertions use the typed AndroidX compatibility helper.
Availability and validation recovery remain
independent of snapshot comparison. Legacy callbacks also remember the actual
network for which recovery was last requested. Switching between already-known
networks triggers recovery even with identical properties and unchanged
validation; a following duplicate callback does not repeat the handover reload.
Tests cover selection changes first observed in link properties or capabilities.
Availability only marks a legacy network recovered when Android reports it as
active. Otherwise the previous recovery baseline is retained, so properties
cached before activation still trigger recovery. Regressions cover inactive
availability/capabilities/link callbacks followed by activation, through either
capabilities or unchanged link properties, with one recovery and no duplicate.
They execute pending reconciliation and verify NAT64 removal in preferences and
the isolated DNSCrypt configuration file.
Capabilities-first handovers reconcile cached DNS/NAT64 settings before marking
the network recovered. The previous recovery snapshot supplies the DNS baseline,
even if an inactive network's cache was updated meanwhile; the snapshot is reused
without another copy and cleared on loss. Controlled regressions check that cached
NAT64 removal and disjoint DNS changes schedule the existing DNSCrypt reconciliation
once, with no repeat from duplicate callbacks or unrelated startup work.
Delayed reconciliation coalesces the latest NAT64 target, including a return to
the saved prefix before the timer fires. A single worker serializes configuration
writes, rechecks changes arriving during I/O, and restarts DNSCrypt after writes
complete. Regressions execute queued work against an isolated configuration file
and assert both file and preference contents, including a handover while the
worker is blocked on file I/O. This adds no polling or extra periodic wakeups.
DNS64 admission accepts only IPv6 /32, /40, /48, /56, /64 and /96 prefixes.
The shared `Utils.isValidDns64Prefix()` validator and legacy text reader compile
their patterns lazily once, with thread-safe initialization, and perform no DNS
lookups. Unsupported NAT64 metadata is treated as absent before
caching: it removes an old DNS64 prefix without
repeated reloads when invalid values change. Active configuration writes also
reject unsupported prefixes. The settings editor rejects the entire invalid list;
the settings reader displays only supported entries without migrating hand-edited
configuration files. Regressions cover every supported length, malformed and
scoped addresses, prefix removal, unchanged invalid metadata and both prefix-source
paths (the legacy description on Android 10 and public getter on Android 11+).
The legacy LinkProperties text reader removes a nonempty interface-name or numeric
scope between the IPv6 address and prefix length before validation (for example,
`64:ff9b::%rmnet_data0/96` becomes `64:ff9b::/96`). It reads only the explicit
`Nat64Prefix:` field; ordinary scoped link addresses never supply a DNS64 prefix.
Manual settings continue to reject scopes. Synthetic regressions cover named and
numeric scopes, malformed tokens and unsupported prefix lengths.
The two metadata-injection regressions need `am instrument --no-hidden-api-checks`
on Android 9+ to populate the private fixture field. This flag is limited to the
test process; production never accesses that field or changes hidden-API policy.
DNS restart decisions preserve the distinction between an unknown previous DNS
list (`null`) and a known empty list. An initial observation with no previous
DNS information does not request a DNS-based restart. With both lists known,
different lists request a restart only when they have no server in common;
NAT64 reconciliation remains independent of that decision. The DNS/NAT64 caches
use the existing transport-type keys (Wi-Fi, cellular or Ethernet), whereas
legacy link snapshots use actual `Network` objects. Availability and loss
callbacks also compare the selected transports' cached DNS lists, so the first
link-properties callback is not the only path that can request reconciliation.
The DNSCrypt timer waits five seconds from the first pending request and uses
the latest reconciliation state; this is separate from VPN reload coalescing.
Live Wi-Fi-to-cellular and cellular-to-Wi-Fi transitions showed one DNSCrypt
restart request per profile per transition after this delay. These observations
do not establish every callback ordering or older Android handover behavior.
The callback regressions also pass on Android 7 using its actual framework
classes. Controlled tests do not establish Android 6 runtime or live CLAT/NAT64
handover behavior.

`pan.alexander.tordnscrypt.modules.ModulesReceiverPackageTest` exercises package
change handling and records the real VPN helper's service requests. In VPN mode,
`PACKAGE_REMOVED` and `PACKAGE_ADDED` events with `EXTRA_REPLACING=true` do not
reload the VPN. Ordinary installs and uninstalls retain their immediate reload
requests. Six cases cover both replacement
events, replacement addition without a preceding removal, ordinary installs and
uninstalls, absent replacement extras and overlapping updates mixed with other
package changes. The tests do not broadcast package changes or start a VPN. No timer,
pending-package collection or additional work on packet processing is introduced.

`ModulesReceiverRootPackageTest` covers root-mode package events with paused
dispatchers: replacements invalidate the installed-app inventory and retain name
refresh, but do not schedule an iptables update. Actual installs and uninstalls,
including events without the replacement extra, still force an update when the
optional refresh setting is disabled. Replacement events do not suppress a
subsequent real uninstall. These tests run no root commands or discovery tasks;
they verify scheduling, not application of rules to the device's firewall.

VPN start, stop and reload callers pass `VPNReason` enum values through the existing
helper methods and intent extra. Logs use enum names. Connectivity recovery reasons
are `NETWORK_AVAILABLE`, `LINK_PROPERTIES_CHANGED`, `CONNECTED_STATE_CHANGED` and
`INTERNET_AVAILABLE`. These reloads wait for a two-second quiet window, capped at five
seconds per pending burst. Other reasons remain immediate. Missing, legacy string
or incorrectly typed extras become `UNKNOWN`; no string matching is performed.
Regressions round-trip every reason through an Intent parcel for START, STOP and
RELOAD, verify invalid-extra fallback and immediate handling of all non-connectivity
reasons, and ensure a connectivity reason cannot delay explicit START.
Reload preparation reads
the latest state. Notifications during an executing reload produce at most one
pending follow-up. Ordinary policy reloads, network loss and firewall network-group
changes bypass this delay. STOP retains its existing scheduling and immediately
cancels pending connectivity work (including immediate firewall network-group
reloads) and cleanup retries; late connectivity requests
cannot undo it. Explicit START or ordinary RELOAD can resume normal processing.
Handler regressions cover bursts, continuous notifications, in-flight follow-ups,
policy priority and stop cancellation, including cancellation of an immediate
connectivity reload queued behind a busy handler. Later routine notifications
cannot postpone an immediate reload. A confirmation regression runs the real
internet-check callback and VPN helper into the handler queue: repeated successful
confirmations retain the quiet window and cannot cancel STOP. JNI availability
notification remains immediate. Receiver tests check the request reasons,
and service recovery tests ensure rejected requests cannot protect a stopped
service from cleanup. Coalescing adds no polling or periodic timer.

`ExtendedDialogFragmentTest` covers retained-dialog restoration after a dismissal
request arrives with fragment state already saved. Dismissal is deferred until
resume instead of retrying on a timer or removing with state loss. Both explicit
`dismissAllowingStateLoss()` calls and window cancellation/dismissal follow this
rule. Normal rotation teardown does not request dismissal, and deferred window
removal does not repeat subclass `onDismiss` callbacks. Tests use an isolated
fragment host for the saved-state sequence and real SettingsActivity windows for
background/resume and activity recreation; no modules or VPN are started.
Real-window cases also recreate the stopped activity with dismissal or cancellation
already pending, then verify removal on resume and absence after another recreation.
The update-check progress dialog has dedicated coverage with its job cancelled
before recreation, ensuring its completed-job handling cannot leave the window open.
That test stops its progress animation before lifecycle transitions so Android's
UI-idle waits complete on older versions without changing device animation settings.

`UpdateCheckAdmissionTest` verifies that manual and automatic requests cannot start
another update check while the previous job is running or finishing cancellation.
Completed, failed and fully cancelled jobs permit another attempt. Start and cancel
handling share a lock, and cancellation retains the job until its work finishes.
Admission tests stop requests before dependency initialization or network access.
Result-callback cases queue update-found and delayed-message results, then replace
the originating job before callbacks run. They verify that stale callbacks cannot
cancel the replacement, close its progress dialog, overwrite its saved result, or
show an old result dialog. Current callbacks still close progress and show results.
These cases use a SettingsActivity host with TopFragment held at CREATED; no update
request, modules or VPN are started.

The same app instrumentation source directory also contains boot-recovery
regressions. `BootCompleteManagerTest` records service requests without launching
them and verifies that VPN/TTL recovery targets the manifest-declared `ServiceVPN`,
while other modes only target `ModulesService`. `ServiceVPNRecoveryTest` runs the
production `onStartCommand` on the main thread, substituting native command delivery
and framework shutdown. It checks bootstrap cleanup, overlapping package-replaced
and Always-on recovery after START, cleanup after RELOAD, and shutdown after explicit
or generated STOP commands. Late recovery cleanup must preserve an accepted start
and its foreground state. Real commandless system Always-on intents and null restart
intents must also preserve an accepted START or RELOAD, while bootstrap and recovery
after STOP remain available. Terminal startup failures release the recovery guard
when no worker remains; a running tunnel or a newer command keeps its protection.
The handler tests also check terminal failure notification and distinguish it from
cleanup retries. Omit the class filter above to run the complete app
instrumentation suite.
