# Vendored android-shell

These five Java files come from the published sources of
`com.jrummyapps:android-shell:1.0.1`:

https://repo.maven.apache.org/maven2/com/jrummyapps/android-shell/1.0.1/android-shell-1.0.1-sources.jar

The package names are retained, with AndroidX annotations. The source is narrowed
to the app's persistent SU console and NFLOG interactive streaming paths, including
their internal command, callback and lifecycle support. Non-root test shells use
the same console implementation with its default `sh` executable.

Unused one-shot execution, environment overrides, SH helpers, SU version/SELinux
helpers, mount/context options, per-command line listeners, close listeners and
unused overloads/constants are removed. The disabled module-version shell path is
also removed; version queries still use `ProcessStarter`. SELinux reflection and
all obsolete SDK checks disappear with those unused helpers.

Failure, EOF, cancellation and timeout paths complete current/queued commands and
release owned resources. A stopped callback handler falls back to direct delivery.
Each shell reuses a scheduler with one cancellable deadline per command, no periodic
polling and no queued timeout while idle; NFLOG creates no scheduler. Console close
handles exit itself, so callers no longer run `exit` as a command. Interruption is
preserved and closes the affected console; other callers reopen it normally.
Stderr appends and result finalization use the same completion lock; cancellation
detaches the finished buffer and late callbacks cannot modify the returned result.
Command completion and timeout atomically claim ownership. A winning timeout
destroys the process before taking the shell monitor, releasing blocked input
writes; a stale deadline cannot destroy the process used by the next command.
Each command block, including its completion markers, is submitted inside braces.
The shell parses the complete block before executing children, so a child cannot
stop draining stdin halfway through submission. Braces keep assignments and working
directory changes in the persistent shell; here-documents remain supported.

The original copyright and Apache-2.0 license headers are retained. Existing
project attribution is in `included_licenses/androidshell_license.txt` and the
app's `res/raw/androidshell_license.txt`; the Apache license text is also included
in both locations.

Both app build scripts compile these sources instead of depending on the AAR.
The separate `eu.chainfire:libsuperuser` dependency and its callers remain intact
for device compatibility. Jetifier is no longer enabled.
