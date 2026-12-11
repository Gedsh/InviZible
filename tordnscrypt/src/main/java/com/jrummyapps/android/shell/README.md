# Vendored android-shell

These five Java files come from the published sources of
`com.jrummyapps:android-shell:1.0.1`:

https://repo.maven.apache.org/maven2/com/jrummyapps/android-shell/1.0.1/android-shell-1.0.1-sources.jar

The package names and shell behavior are preserved. The only source changes are
the migration of `NonNull`, `Nullable`, and `WorkerThread` imports to AndroidX in
`Shell.java` and `CommandResult.java`, with modification notices in their headers.
Keep subsequent fixes separate from this import so they can be reviewed against
the published version.

The original copyright and Apache-2.0 license headers are retained. Existing
project attribution is in `included_licenses/androidshell_license.txt` and the
app's `res/raw/androidshell_license.txt`; the Apache license text is also included
in both locations.

Both app build scripts compile these sources instead of depending on the AAR.
The separate `eu.chainfire:libsuperuser` dependency and its callers remain intact
for device compatibility. Jetifier is no longer enabled.
