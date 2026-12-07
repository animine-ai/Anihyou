//! `arex`: runs an AREX extension outside the APK, with the same Wasmtime profile, the same guest ABI and the same
//! per-call limits as the app's native runtime (tools/ep02-android/native). It plans, fetches (live or from fixture
//! files), parses and routes, and shows what the app would see, how much fuel each call took and why a page or a
//! navigation target was refused.
//!
//! Nothing here is used by the app; it exists so the extension, its requests and its routing can be checked on a
//! computer before an APK is built.
mod fetch;
mod runtime;

use anyhow::{Context, Result, anyhow, bail, ensure};
use serde_json::{Value, json};
use std::{collections::BTreeMap, fs, path::PathBuf};

const USAGE: &str = "\
arex: run an AREX extension outside the APK

USAGE
  arex validate <package>
  arex plan     <package> [context options]
  arex parse    <package> <parse-input.json> [--json]
  arex run      <package> [context options] (--live | --fixture <requestId>=<file>...) [--json] [--save <dir>]
  arex nav      <package> --series <key> [--season <n>] [--episode <n>] [--track DE_SUB|DE_DUB] [--hint <url>]
                          (--live | --fixture <file>) [--json]

<package> is a .arex archive or a bare module.wasm.

CONTEXT OPTIONS
  --roles <list>         source roles, comma separated (default: CALENDAR,RECENT,POSTPONEMENT)
  --targets <file>       JSON array of DIRECT targets (ExtensionTargetV1)
  --observed-at <time>   ISO instant (default: now)
  --extension-id <id>    default: manifest, else de.aniworld
  --provider-id <id>     default: manifest, else aniworld
  --allow-host <host>    granted host for a bare module (repeatable; a .arex uses its manifest)

LIMITS (defaults match the app)
  --fuel <n>             fuel for parse calls (default 100000000, the host's ceiling); plan calls get 10000000
  --deadline-ms <n>      wall clock per call (default 10000)
";

fn main() {
    if let Err(error) = run(std::env::args().skip(1).collect()) {
        eprintln!("error: {error:#}");
        std::process::exit(1);
    }
}

struct Args {
    positional: Vec<String>,
    options: BTreeMap<String, Vec<String>>,
    flags: Vec<String>,
}

impl Args {
    fn parse(raw: Vec<String>) -> Result<Self> {
        const FLAGS: &[&str] = &["--live", "--json", "--help"];
        let mut positional = Vec::new();
        let mut options: BTreeMap<String, Vec<String>> = BTreeMap::new();
        let mut flags = Vec::new();
        let mut iter = raw.into_iter();
        while let Some(arg) = iter.next() {
            if FLAGS.contains(&arg.as_str()) {
                flags.push(arg);
            } else if arg.starts_with("--") {
                let value = iter.next().ok_or_else(|| anyhow!("{arg} needs a value"))?;
                options.entry(arg).or_default().push(value);
            } else {
                positional.push(arg);
            }
        }
        Ok(Self { positional, options, flags })
    }
    fn one(&self, name: &str) -> Option<&str> {
        self.options.get(name).and_then(|v| v.last()).map(String::as_str)
    }
    fn all(&self, name: &str) -> Vec<String> {
        self.options.get(name).cloned().unwrap_or_default()
    }
    fn flag(&self, name: &str) -> bool {
        self.flags.iter().any(|f| f == name)
    }
    fn number(&self, name: &str, default: u64) -> Result<u64> {
        self.one(name).map(|v| v.parse().with_context(|| format!("{name} is not a number"))).unwrap_or(Ok(default))
    }
}

fn run(raw: Vec<String>) -> Result<()> {
    let args = Args::parse(raw)?;
    if args.flag("--help") || args.positional.is_empty() {
        print!("{USAGE}");
        return Ok(());
    }
    let command = args.positional[0].as_str();
    let path = args.positional.get(1).ok_or_else(|| anyhow!("missing <package>\n\n{USAGE}"))?;
    let package = runtime::Package::load(&PathBuf::from(path), &args.all("--allow-host"))?;
    let limits = runtime::Limits {
        parse_fuel: args.number("--fuel", runtime::PARSE_FUEL)?,
        deadline_millis: args.number("--deadline-ms", runtime::DEADLINE_MILLIS)?,
    };
    match command {
        "validate" => validate(&package),
        "plan" => {
            let context = context(&args, &package)?;
            let (plan, metrics) = package.plan(&json!({"schemaVersion": 1, "context": context}), &limits)?;
            eprintln!("{metrics}");
            println!("{}", serde_json::to_string_pretty(&plan)?);
            Ok(())
        }
        "parse" => {
            let file = args.positional.get(2).ok_or_else(|| anyhow!("missing <parse-input.json>"))?;
            let input: Value = serde_json::from_slice(&fs::read(file)?)?;
            let (output, metrics) = package.parse(&input, &limits)?;
            eprintln!("{metrics}");
            report_parse(&output, args.flag("--json"))
        }
        "run" => run_refresh(&args, &package, &limits),
        "nav" => navigate(&args, &package, &limits),
        other => bail!("unknown command {other}\n\n{USAGE}"),
    }
}

fn validate(package: &runtime::Package) -> Result<()> {
    package.validate()?;
    println!("module      {} bytes, sha256 {}", package.module.len(), package.module_digest);
    println!("extension   {} / {}", package.extension_id, package.provider_id);
    println!("hosts       {}", if package.hosts.is_empty() { "(none granted)".into() } else { package.hosts.join(", ") });
    println!("profile     ok: Wasmtime 48.0.3 Cranelift, AREX MVP feature set, exports and imports as the app requires");
    Ok(())
}

fn context(args: &Args, package: &runtime::Package) -> Result<Value> {
    let roles: Vec<String> = args
        .one("--roles")
        .unwrap_or("CALENDAR,RECENT,POSTPONEMENT")
        .split(',')
        .map(|r| r.trim().to_uppercase())
        .filter(|r| !r.is_empty())
        .collect();
    let targets = match args.one("--targets") {
        Some(file) => serde_json::from_slice::<Value>(&fs::read(file)?).context("--targets")?,
        None => json!([]),
    };
    ensure!(targets.is_array(), "--targets must hold a JSON array");
    Ok(json!({
        "extensionId": args.one("--extension-id").unwrap_or(&package.extension_id),
        "providerId": args.one("--provider-id").unwrap_or(&package.provider_id),
        "sourceRoles": roles,
        "observedAt": args.one("--observed-at").map(str::to_owned).unwrap_or_else(fetch::now_iso),
        "targets": targets,
    }))
}

/// Reads a `requestId=file` fixture list into the envelopes the host would have built from those bodies.
fn fixture_map(args: &Args) -> Result<BTreeMap<String, PathBuf>> {
    args.all("--fixture")
        .into_iter()
        .map(|item| {
            let (id, file) = item.split_once('=').ok_or_else(|| anyhow!("--fixture wants <requestId>=<file>"))?;
            Ok((id.to_owned(), PathBuf::from(file)))
        })
        .collect()
}

fn run_refresh(args: &Args, package: &runtime::Package, limits: &runtime::Limits) -> Result<()> {
    let live = args.flag("--live");
    let fixtures = fixture_map(args)?;
    ensure!(live || !fixtures.is_empty(), "run needs --live or at least one --fixture <requestId>=<file>");
    let context = context(args, package)?;
    let (plan, metrics) = package.plan(&json!({"schemaVersion": 1, "context": context}), limits)?;
    eprintln!("plan   {metrics}");
    let requests = plan["requests"].as_array().cloned().unwrap_or_default();
    let mut responses = Vec::new();
    for request in &requests {
        let id = request["requestId"].as_str().unwrap_or_default();
        let role = request["sourceRole"].as_str().unwrap_or_default();
        let url = request["url"].as_str().unwrap_or_default();
        package.check_url(url).with_context(|| format!("request {id} asks for a host the package was not granted"))?;
        let fetched = if let Some(file) = fixtures.get(id) {
            fetch::fixture(url, file)?
        } else if live {
            fetch::live(url, &package.hosts)?
        } else {
            fetch::Fetched::skipped()
        };
        eprintln!("fetch  {id:<24} {role:<12} {:<9} {:>8} B  {url}", fetched.label(), fetched.body.as_ref().map_or(0, |b| b.len()));
        if let (Some(dir), Some(body)) = (args.one("--save"), &fetched.body) {
            fs::create_dir_all(dir)?;
            fs::write(PathBuf::from(dir).join(format!("{id}.html")), body)?;
        }
        responses.push(fetched.envelope(id, Some(role)));
    }
    // The host parses each response in its own call with its own fuel (ExtensionHostCoordinator), so this does too:
    // the fuel shown per response is what the app grants and spends.
    let mut observations = Vec::new();
    let mut reports = Vec::new();
    for response in responses {
        let input = json!({"schemaVersion": 1, "context": context, "responses": [response]});
        let (output, metrics) = package.parse(&input, limits)?;
        eprintln!("parse  {:<24} {}", response["requestId"].as_str().unwrap_or("?"), metrics);
        if let Some(error) = output.get("error") {
            bail!("the guest refused the input: {error}");
        }
        observations.extend(output["observations"].as_array().cloned().unwrap_or_default());
        reports.extend(output["responseReports"].as_array().cloned().unwrap_or_default());
    }
    report_parse(&json!({"schemaVersion": 1, "observations": observations, "responseReports": reports}), args.flag("--json"))
}

fn report_parse(output: &Value, as_json: bool) -> Result<()> {
    if as_json {
        println!("{}", serde_json::to_string_pretty(output)?);
        return Ok(());
    }
    if let Some(error) = output.get("error") {
        bail!("the guest refused the input: {error}");
    }
    for report in output["responseReports"].as_array().into_iter().flatten() {
        println!("report {:<24} {:<8} {}", report["requestId"].as_str().unwrap_or("?"),
            report["outcome"].as_str().unwrap_or("?"), compact(&report["diagnostics"]));
    }
    let observations = output["observations"].as_array().cloned().unwrap_or_default();
    let mut counts: BTreeMap<(String, String), usize> = BTreeMap::new();
    for o in &observations {
        *counts.entry((o["sourceRole"].as_str().unwrap_or("?").into(), o["claimKind"].as_str().unwrap_or("?").into()))
            .or_default() += 1;
    }
    println!("\n{} observations", observations.len());
    for ((role, kind), n) in counts {
        println!("  {role:<12} {kind:<20} {n}");
    }
    println!();
    for o in observations.iter().take(400) {
        let marker = o["scheduleMarker"].as_str().filter(|m| *m != "NONE").map(|m| format!(" [{m}]")).unwrap_or_default();
        println!("  {:<12} {:<34.34} S{} {}{} {:<6} {}{}{}",
            o["sourceRole"].as_str().unwrap_or("?"),
            o["rawTitle"].as_str().unwrap_or("?"),
            o["sourceSeason"].as_i64().map_or("?".into(), |s| s.to_string()),
            o["installment"]["kind"].as_str().map_or("", |k| if k == "EPISODE" { "E" } else { k }),
            o["installment"]["number"].as_str().unwrap_or("?"),
            o["track"].as_str().unwrap_or("?"),
            o["parsedTimestamp"].as_str().map(str::to_owned).or_else(|| o["sourceDateText"].as_str().map(|d|
                o["sourceTimeText"].as_str().map_or(d.to_owned(), |t| format!("{d} {t}")))).unwrap_or_else(|| "-".into()),
            if o["approximate"].as_bool() == Some(true) { " ~" } else { "" },
            marker);
    }
    Ok(())
}

fn compact(value: &Value) -> String {
    match value.as_array() {
        Some(items) if !items.is_empty() => items
            .iter()
            .map(|d| format!("{}: {}", d["code"].as_str().unwrap_or("?"), d["message"].as_str().unwrap_or("")))
            .collect::<Vec<_>>()
            .join("; "),
        _ => String::new(),
    }
}

fn navigate(args: &Args, package: &runtime::Package, limits: &runtime::Limits) -> Result<()> {
    // --kind catalog asks the provider's full list, --kind season one series' seasons and episodes.
    let kind = args.one("--kind").map(str::to_uppercase).unwrap_or_else(|| if args.one("--episode").is_some() { "EPISODE".into() } else { "OVERVIEW".into() });
    ensure!(matches!(kind.as_str(), "OVERVIEW" | "EPISODE" | "CATALOG" | "SEASON"), "--kind is overview, episode, catalog or season");
    let series = if kind == "CATALOG" { args.one("--series").unwrap_or("catalog") } else {
        args.one("--series").ok_or_else(|| anyhow!("nav needs --series <providerSeriesKey>"))? };
    let episode = args.one("--episode");
    let season = args.one("--season").map(str::parse::<i64>).transpose().context("--season")?;
    let track = args.one("--track").map(str::to_uppercase);
    ensure!(episode.is_none() || (season.is_some() && track.is_some()), "an EPISODE target needs --season and --track too");
    let context = json!({
        "schemaVersion": 1,
        "extensionId": args.one("--extension-id").unwrap_or(&package.extension_id),
        "providerId": args.one("--provider-id").unwrap_or(&package.provider_id),
        "observedAt": args.one("--observed-at").map(str::to_owned).unwrap_or_else(fetch::now_iso),
        "targetKind": kind,
        "targetToken": "cli-navigation",
        "providerSeriesKey": series,
        "providerRouteHint": args.one("--hint"),
        "sourceSeason": season,
        "providerEpisode": episode,
        "track": track,
    });
    let (plan, metrics) = package.call_json("plan_navigation", &context, 64 * 1024, runtime::PLAN_FUEL, limits)?;
    eprintln!("plan   {metrics}");
    let requests = plan["requests"].as_array().cloned().unwrap_or_default();
    if requests.is_empty() {
        println!("no request planned: the extension refuses this target before fetching (check key, season, episode, track and hint)");
        return Ok(());
    }
    let mut responses = Vec::new();
    for request in &requests {
        let id = request["requestId"].as_str().unwrap_or_default();
        let url = request["url"].as_str().unwrap_or_default();
        package.check_url(url)?;
        let fetched = match args.one("--fixture") {
            Some(file) => fetch::fixture(url, &PathBuf::from(file))?,
            None if args.flag("--live") => fetch::live(url, &package.hosts)?,
            None => bail!("nav needs --live or --fixture <file>"),
        };
        eprintln!("fetch  {id:<12} {:<9} {:>8} B  {url}{}", fetched.label(), fetched.body.as_ref().map_or(0, |b| b.len()),
            fetched.final_url.as_deref().filter(|f| *f != url).map(|f| format!("  -> {f}")).unwrap_or_default());
        responses.push(fetched.envelope(id, None));
    }
    let input = json!({"schemaVersion": 1, "context": context, "responses": responses});
    let cap = if kind == "CATALOG" { 1024 * 1024 } else { 64 * 1024 };
    let (output, metrics) = package.call_json("parse_navigation", &input, cap, limits.parse_fuel, limits)?;
    eprintln!("parse  {metrics}");
    if kind == "CATALOG" || kind == "SEASON" {
        if args.flag("--json") { println!("{}", serde_json::to_string_pretty(&output)?); }
        if kind == "CATALOG" {
            let entries = output["entries"].as_array().cloned().unwrap_or_default();
            println!("series {}", entries.len());
            for entry in entries.iter().take(5) { println!("  {}  {}", entry["providerSeriesKey"].as_str().unwrap_or("?"), entry["title"].as_str().unwrap_or("?")); }
        } else {
            println!("seasons {}  shown {}  episodes {}", output["seasons"], output["sourceSeason"], output["episodes"].as_array().map_or(0, |e| e.len()));
        }
        return Ok(());
    }
    if args.flag("--json") {
        println!("{}", serde_json::to_string_pretty(&output)?);
    }
    match output["targets"].as_array().and_then(|t| t.first()) {
        Some(target) => println!("open   {}", target["url"].as_str().unwrap_or("?")),
        None => println!("no target: the page did not confirm this {} (wrong key or season, episode not listed, or the track is missing)",
            if episode.is_some() { "episode and track" } else { "series" }),
    }
    Ok(())
}
