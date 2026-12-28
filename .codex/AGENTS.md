# Project working agreements

## Scope and collaboration

- Load project preferences from this file, not the root `AGENTS.md`.
- Store Codex-specific notes, scripts, and artifacts under `.codex/`; temporary build and test artifacts may use ignored build directories or `/tmp`.
- Keep patches focused and reviewable. When working through findings, implement the requested finding without folding in unrelated cleanup.
- Preserve unrelated working-tree changes and machine-local configuration, including `settings.gradle`.
- Do not run `git add` or create commits. Leave changes for manual review; suggest a concise commit title when asked.
- Format commit title suggestions as lowercase Conventional Commit titles: `fix: tcp uid recovery in close_wait sessions`. Use an appropriate lowercase prefix such as `fix:`, `perf:`, `refactor:`, `test:`, or `docs:` and keep the description lowercase.
- Ask before adding production dependencies. Continue routine implementation and validation within the already authorized scope without repeatedly asking for confirmation.
- When asked to discuss or analyze without changes, keep that work read-only.

## Implementation

- Use Kotlin for new classes unless they are extracted or refactored from pure Java sources.
- Do not introduce `goto`.
- Use braces for all `if` and `else` branches in new or modified Java and Kotlin code, including single-statement branches.
- Preserve commented-out diagnostic logging and leave unused declarations unless their removal is requested.
- Include unused-function checks for relevant classes in cleanup reviews. Search production callers, tests, reflective access, and framework/JNI entry points before recommending removal; distinguish truly unused functions from indirectly invoked ones.
- Preserve behavior unless a behavior change is requested or necessary to fix the agreed finding. Explain any intentional change.
- Consider JNI callers and native code together: ownership, reference lifetimes, exceptions, shutdown ordering, and retry behavior can cross the language boundary.
- Balance speed, battery consumption, and aggregate memory usage on mobile devices. Avoid unnecessary allocations, scans, formatting, polling, and wake-ups.
- Keep compatibility with supported older Android versions and ARMv7 as well as ARM64. Do not assume modern platform APIs, proc layouts, or permissions are available everywhere.

## Clean Architecture

- Keep domain and data layers platform-independent. They must not contain Android-specific code or depend on Android types indirectly through platform-dependent models.
- Place Android-specific implementations in the relevant feature's presentation layer or its relevant `utils` package. Keep UI models and UI mapping in presentation; keep reusable platform integration in the relevant `utils` package.
- Give the presentation layer its own entities. Do not use presentation entities in platform-independent domain or data layers; map between layer-specific entities at their boundaries.
- Avoid using presentation entities in platform-dependent `utils` packages unless a concrete efficiency or simplicity benefit specifically requires it. Keep any such exception narrow and explain the reason.
- Use interactors for data calculations and for combining data from different repositories.
- In simple cases, presentation may call a repository directly without an interactor when no additional calculations or repository coordination are needed.
- In exceptional cases, presentation may call platform-dependent code in the relevant `utils` classes directly when needed for simplicity or efficiency. Keep the exception narrow and explain the concrete benefit.
- Use repositories to collect and transform data from different data sources.
- Use platform-independent data-source contracts to call implementations provided by the relevant platform-specific sources. Keep Android API calls in those outer implementations and inject them through the contracts.
- Prefer constructor injection for dependencies and field injection where framework-created objects require it. Avoid retrieving dependencies through `AppComponent` getters. Framework entry points may use the existing component injection entry point when necessary; do not turn it into a service locator.

## Regression, functional, and memory tests

- For behavioral fixes, add or extend a regression that exercises the actual failure and asserts the intended result. Demonstrate failure before the fix when practical.
- Use standard Android JUnit instrumentation tests with native C fixtures for native behavior. Do not introduce Python test runners or a Linux-specific native build.
- Group tests by the production C source file where practical; keep them runnable from Android Studio and Gradle.
- Check observable behavior, not just implementation details: policy decisions, packet output, forwarded bytes, session transitions, and recovery after failures.
- Use real local sockets, pipes, and descriptors where they improve functional coverage. Use controlled callbacks and fault injection for deterministic errors, timing, policy, and routing.
- Cover relevant IPv4/IPv6 paths, legacy proc and JNI lookups, unknown and root UIDs, stale records/events, boundary values, and sequence wraparound when affected.
- For memory or lifecycle changes, verify allocation, socket, file, and JNI-reference balance across success, failure, retry, and cleanup. Exercise allocation failure and partial initialization where relevant.
- For concurrency changes, check overlapping start/stop/reload, cleanup completion, cancellation, stale callbacks, and resource ownership where applicable.
- Run ASan/UBSan on supported Android devices for native memory changes. Do not use LeakSanitizer or claim sanitizer success proves there are no leaks; retain explicit resource-balance checks.
- Always resolve build and lint dependencies from official repositories (Google Maven, Maven Central, Gradle Plugin Portal, or the dependency publisher's official repository). Use Gradle's normal cache; do not replace repositories with temporary local Maven mirrors or manually assembled artifact directories. Preserve pinned versions and retry official sources when downloads fail.
- Check compiler and linter warnings alongside tests, including changed test sources. Use Android Lint for Android changes and appropriate native diagnostics for C/C++ changes. Inspect findings against the changed lines, fix actionable warnings introduced by the patch, and distinguish pre-existing project warnings/errors from new findings. Report checks that could not run; do not suppress warnings merely to make validation pass.
- Android Studio Java and Kotlin inspections are optional and run on demand: when requested, when investigating unexplained IDE warnings, or when a substantial refactor warrants them. Routine validation uses compiler warnings, Gradle Android Lint, relevant regression tests and manual review of changed lines; do not add another analyzer solely to replace IDE inspections. When running IDE inspections, use the project's inspection profile, wait for configuration and indexing, and verify that the intended source files were analyzed. Report IDE inspection results separately from Gradle lint, including any limitations; an empty report from an unloaded project is not a pass.
- Do not add tests for documentation-only or trivial reversible edits unless there is behavior to verify.

## UI test setup

- Run UI tests in a debug application with a distinct application ID suffix and its matching test APK, installed explicitly in the main profile (`--user 0`). Verify the actual APK application IDs before installing. Do not change the user's installed app, work profile, or Secure Folder preferences/data. Remove temporary app and test packages after validation.
- Accept the agreement through test setup, not UI clicks. Reuse `AcceptedAgreementRule`: it synchronously sets `PreferenceKeys.AGREEMENT_ACCEPTED` (`Agreement`) in the target app's `SharedPreferencesModule.APP_PREFERENCES_NAME` (`TorPlusDNSCryptPref`) and restores the previous value afterward. Ensure this setup runs before any activity launch; use an outer rule/`RuleChain` when an activity rule launches automatically. Do not write it to the test APK's preferences or default preferences.
- Prefer a fragment/test host and synthetic records or injected dependencies when testing rendering, scrolling, menus, or lifecycle. Launch `MainActivity` only when the behavior requires it. Avoid starting real modules, services, root shells, or a VPN solely to populate a UI.
- Configure the intended operation mode before launching the UI, keeping `PreferenceRepository`'s `OPERATION_MODE` and `ModulesStatus.mode` consistent. For mode-independent UI tests, prefer `PROXY_MODE` with stopped modules/firewall. When a screen requires VPN/root state, supply controlled state and synthetic data without starting the actual VPN or requesting root. Reuse existing state fixtures where suitable.
- Keep root execution disabled for ordinary UI tests: `RUN_MODULES_WITH_ROOT` belongs to default preferences; `ROOT_IS_AVAILABLE` and `OPERATION_MODE` belong to `PreferenceRepository`. Save and restore all preferences, singleton module states, and saved-running flags that the test changes. Do not alter device-wide root grants, VPN consent, always-on VPN, or lockdown settings to make a UI test pass.
- Agreement, root-grant, and Android VPN-consent dialogs are not steps in ordinary UI tests. If one appears unexpectedly, correct the fixture/setup instead of automating approval. Tests specifically exercising these flows, real root behavior, or live VPN lifecycle must be identified separately and run only within the user's authorized device-testing scope.

## Device validation

- Check the available SDK, NDK, JDK, connected device, Android version, and ABI before choosing build and test commands. Do not assume a previously connected phone is still selected.
- When changed behavior is expected to differ across Android versions, ask the user to connect appropriate devices for the affected versions or API boundaries. Explain which behavior needs validation on each device; do not treat a pass on one version as coverage of the others. Continue independent checks while waiting and report any remaining device-validation gaps.
- Prefer the dedicated test APK. Distinguish instrumentation tests, real app/VPN lifecycle checks, and live external-network tests.
- Start with affected tests; run the full relevant suite after meaningful native behavior changes. Repeat checks when a change, failure, or unresolved concern warrants it.
- Use `tordnscrypt/tests/native/README.md` for current commands. The standalone suite is `:native-tests:connectedDebugAndroidTest`; use `--configure-on-demand`, explicit device selection when needed, and supported sanitizer/baseline options.
- Verify old Android `/proc` behavior on an appropriate connected device when available. Synthetic proc fixtures do not establish real-device proc compatibility.
- Allow time for firewall approval during real network tests. Investigate network or device restrictions separately from code failures; report blocked checks accurately.
- Investigate the first native assertion failure before interpreting later failures, since interrupted native fixtures may leave the instrumentation process unsuitable for further tests.
- When observing logcat during user testing, continue until the user finishes and assess the complete lifecycle sequence, including exit and cleanup. Do not diagnose memory corruption from ordinary network errors alone.

## Documentation and review

- Update the relevant test README alongside behavior and regression changes. Describe new coverage, intentional limitations, and changed commands or test counts when maintained there.
- Keep documentation consistent with the final implementation, including fixes completed in preceding patches when coverage descriptions were missed.
- For a review request, inspect the current uncommitted diff and relevant callers/tests without editing it. Prioritize actionable correctness, race, resource, compatibility, and regression issues; avoid speculative findings and cosmetic churn.
- Report findings with file locations, a concrete trigger, impact, and a focused remedy. If none are found, say so plainly.
- Distinguish static review, successful compilation by ABI, device test results, and unrun real app/network checks. Never present an earlier test run as a new one.
- Summarize what changed and why, validation results, expected skips, and any material remaining limitations. State when tests were not rerun.
