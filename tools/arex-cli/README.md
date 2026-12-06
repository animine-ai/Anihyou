# arex: AREX extensions outside the APK

Runs an extension with the app's Wasmtime 48.0.3 profile, guest ABI and limits (copied from
`tools/ep02-android/native`), so its requests, parsing and navigation can be checked on a computer.

```bash
cargo +1.95.0 build --release
```

```bash
# Profile, exports, imports, granted hosts
target/release/arex validate de.aniworld-1.0.4.arex

# The requests the app would send for these roles
target/release/arex plan module.wasm --roles CALENDAR,RECENT,POSTPONEMENT

# Plan, fetch live like the app (https only, granted hosts, manual redirects, 2 MiB), parse, summarize
target/release/arex run de.aniworld.arex --live --save /tmp/pages

# Same with saved pages instead of the network
target/release/arex run module.wasm --fixture calendar=calendar.html --fixture recent=recent.html

# DIRECT targets: a JSON array of ExtensionTargetV1 objects
target/release/arex run module.wasm --roles DIRECT --targets targets.json --live

# Provider navigation (what a tap on a streaming link resolves to)
target/release/arex nav de.aniworld.arex --series frieren --live
target/release/arex nav de.aniworld.arex --series frieren --season 1 --episode 3 --track DE_SUB --live
```

Every call prints guest time, compile time, fuel used against the app's grant (plan 10M, parse 100M) and the
guest's diagnostics. A call that runs out of fuel here fails on the device too. `--json` prints the raw guest output.
