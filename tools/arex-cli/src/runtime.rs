//! The app's guest runtime, rebuilt for a desktop: the engine configuration, the store limits, the diagnostic import
//! and the call sequence are copied from tools/ep02-android/native/src/lib.rs. Keep the two in step: a guest that runs
//! here and traps on the device, or the other way round, makes this tool lie.
use anyhow::{Context, Result, anyhow, bail, ensure};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{fs, io::Read, path::Path, time::Instant};
use wasmtime::{
    Caller, Config, Engine, ExternType, Linker, Module, Store, StoreLimits, StoreLimitsBuilder, Strategy, ValType,
    WasmFeatures,
};

const MAX_MODULE_BYTES: usize = 8 * 1024 * 1024;
const MAX_INPUT_BYTES: usize = 4 * 1024 * 1024;
const MAX_MEMORY_BYTES: usize = 32 * 1024 * 1024;
const MAX_DIAGNOSTIC_CALLS: u32 = 32;
const MAX_DIAGNOSTIC_BYTES: usize = 8 * 1024;
const EPOCH_TICK_MILLIS: u64 = 5;

/// ExtensionHostCoordinator.PLAN_LIMITS.fuel
pub const PLAN_FUEL: u64 = 10_000_000;
/// ExtensionHostCoordinator.MAX_PARSE_FUEL_GRANT: what the host grants a parse that needs more than its default.
pub const PARSE_FUEL: u64 = 100_000_000;
/// ExtensionHostCoordinator.DEADLINE_MILLIS
pub const DEADLINE_MILLIS: u64 = 10_000;

pub struct Limits {
    pub parse_fuel: u64,
    pub deadline_millis: u64,
}

pub struct Package {
    pub module: Vec<u8>,
    pub module_digest: String,
    pub extension_id: String,
    pub provider_id: String,
    pub hosts: Vec<String>,
    engine: Engine,
}

#[derive(Default)]
struct State {
    limits: StoreLimits,
    diagnostic_calls: u32,
    diagnostic_bytes: usize,
    diagnostics: Vec<String>,
}

fn engine() -> Result<Engine> {
    let mut config = Config::new();
    config
        .strategy(Strategy::Cranelift)
        .consume_fuel(true)
        .epoch_interruption(true)
        .wasm_gc(false)
        .wasm_features(WasmFeatures::GC_TYPES, false)
        .wasm_features(WasmFeatures::REFERENCE_TYPES, false)
        .wasm_features(WasmFeatures::FUNCTION_REFERENCES, false)
        .wasm_features(WasmFeatures::EXCEPTIONS, false)
        .wasm_features(WasmFeatures::THREADS, false)
        .wasm_features(WasmFeatures::COMPONENT_MODEL, false)
        .wasm_simd(false)
        .wasm_relaxed_simd(false)
        .wasm_bulk_memory(false)
        .wasm_multi_value(false)
        .wasm_multi_memory(false)
        .wasm_memory64(false)
        .wasm_extended_const(false)
        .wasm_stack_switching(false)
        .wasm_shared_everything_threads(false)
        .wasm_wide_arithmetic(false)
        .wasm_tail_call(false)
        .wasm_custom_page_sizes(false)
        .wasm_branch_hinting(false)
        .signals_based_traps(false)
        .memory_reservation(MAX_MEMORY_BYTES as u64)
        .memory_guard_size(0)
        .memory_reservation_for_growth(0);
    #[allow(deprecated)]
    {
        config.wasm_legacy_exceptions(false);
    }
    let engine = Engine::new(&config)?;
    let ticker = engine.clone();
    std::thread::spawn(move || loop {
        std::thread::sleep(std::time::Duration::from_millis(EPOCH_TICK_MILLIS));
        ticker.increment_epoch();
    });
    Ok(engine)
}

fn sha256(bytes: &[u8]) -> String {
    Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect()
}

impl Package {
    pub fn load(path: &Path, extra_hosts: &[String]) -> Result<Self> {
        let bytes = fs::read(path).with_context(|| format!("read {}", path.display()))?;
        let (module, manifest) = if bytes.starts_with(b"PK") {
            let mut archive = zip::ZipArchive::new(std::io::Cursor::new(bytes)).context("open .arex archive")?;
            let mut entry = |name: &str| -> Result<Vec<u8>> {
                let mut file = archive.by_name(name).with_context(|| format!("{name} missing in package"))?;
                let mut out = Vec::new();
                file.by_ref().take(MAX_MODULE_BYTES as u64 + 1).read_to_end(&mut out)?;
                Ok(out)
            };
            let module = entry("module.wasm")?;
            let manifest: Value = serde_json::from_slice(&entry("manifest.json")?).context("manifest.json")?;
            (module, Some(manifest))
        } else {
            (bytes, None)
        };
        ensure!(!module.is_empty() && module.len() <= MAX_MODULE_BYTES, "module size out of bounds");
        let text = |key: &str, default: &str| {
            manifest.as_ref().and_then(|m| m[key].as_str()).unwrap_or(default).to_owned()
        };
        let mut hosts: Vec<String> = manifest
            .as_ref()
            .and_then(|m| m["allowedHosts"].as_array())
            .map(|a| a.iter().filter_map(|h| h.as_str().map(str::to_owned)).collect())
            .unwrap_or_default();
        hosts.extend(extra_hosts.iter().cloned());
        if manifest.is_none() && hosts.is_empty() {
            // A bare module has no manifest; AniWorld's own host keeps the default useful.
            hosts.push("aniworld.to".into());
        }
        Ok(Self {
            module_digest: sha256(&module),
            module,
            extension_id: text("extensionId", "de.aniworld"),
            provider_id: text("providerId", "aniworld"),
            hosts,
            engine: engine()?,
        })
    }

    /// Wasmtime's validation under the AREX profile plus the import/export surface the Kotlin verifier enforces.
    pub fn validate(&self) -> Result<Module> {
        let module = Module::new(&self.engine, &self.module).map_err(|e| anyhow!("Wasmtime rejected the module under the AREX profile: {e:#}"))?;
        for import in module.imports() {
            ensure!(import.module() == "arex_v1" && import.name() == "diagnostic",
                "import {}.{} is not part of AREX v1", import.module(), import.name());
        }
        let exports: Vec<_> = module.exports().map(|e| (e.name().to_owned(), e.ty())).collect();
        let signature = |name: &str, params: &[ValType], results: &[ValType]| -> Result<()> {
            let (_, ty) = exports.iter().find(|(n, _)| n == name).ok_or_else(|| anyhow!("export {name} missing"))?;
            let ExternType::Func(f) = ty else { bail!("export {name} is not a function") };
            let p: Vec<_> = f.params().map(|t| t.to_string()).collect();
            let r: Vec<_> = f.results().map(|t| t.to_string()).collect();
            ensure!(p == params.iter().map(|t| t.to_string()).collect::<Vec<_>>()
                && r == results.iter().map(|t| t.to_string()).collect::<Vec<_>>(), "export {name} has the wrong signature");
            Ok(())
        };
        signature("arex_alloc", &[ValType::I32], &[ValType::I32])?;
        signature("arex_free", &[ValType::I32, ValType::I32], &[])?;
        for name in ["plan_requests", "parse_responses", "plan_navigation", "parse_navigation"] {
            signature(name, &[ValType::I32, ValType::I32], &[ValType::I64])?;
        }
        ensure!(exports.iter().any(|(n, t)| n == "memory" && matches!(t, ExternType::Memory(_))), "memory export missing");
        Ok(module)
    }

    pub fn check_url(&self, url: &str) -> Result<()> {
        let rest = url.strip_prefix("https://").ok_or_else(|| anyhow!("not https: {url}"))?;
        let host = rest.split(['/', '?', '#']).next().unwrap_or_default();
        ensure!(!host.contains('@') && !host.contains(':'), "user info or port in {url}");
        ensure!(self.hosts.iter().any(|h| h == host), "host {host} not granted ({})", self.hosts.join(", "));
        Ok(())
    }

    pub fn plan(&self, input: &Value, limits: &Limits) -> Result<(Value, String)> {
        self.call_json("plan_requests", input, 64 * 1024, PLAN_FUEL, limits)
    }

    pub fn parse(&self, input: &Value, limits: &Limits) -> Result<(Value, String)> {
        self.call_json("parse_responses", input, 1024 * 1024, limits.parse_fuel, limits)
    }

    pub fn call_json(&self, export: &str, input: &Value, max_output: usize, fuel: u64, limits: &Limits) -> Result<(Value, String)> {
        let bytes = serde_json::to_vec(input)?;
        let (output, metrics) = self.call(export, &bytes, max_output, fuel, limits.deadline_millis)?;
        let value: Value = serde_json::from_slice(&output).with_context(|| format!("{export} returned no JSON"))?;
        Ok((value, metrics))
    }

    fn call(&self, export: &str, input: &[u8], max_output: usize, fuel: u64, deadline_millis: u64) -> Result<(Vec<u8>, String)> {
        ensure!(input.len() <= MAX_INPUT_BYTES, "input of {} bytes is above the host limit", input.len());
        let compiled = Instant::now();
        let module = self.validate()?;
        let compile = compiled.elapsed();
        let mut store = Store::new(&self.engine, State {
            limits: StoreLimitsBuilder::new().memory_size(MAX_MEMORY_BYTES).instances(1).memories(1).tables(1)
                .table_elements(4096).build(),
            ..State::default()
        });
        store.limiter(|s| &mut s.limits);
        store.set_fuel(fuel)?;
        store.set_epoch_deadline((deadline_millis.saturating_add(EPOCH_TICK_MILLIS - 1) / EPOCH_TICK_MILLIS).max(1));
        store.epoch_deadline_trap();
        let mut linker = Linker::new(&self.engine);
        linker.func_wrap("arex_v1", "diagnostic", |mut caller: Caller<'_, State>, pointer: i32, length: i32| -> wasmtime::Result<i32> {
            let calls = caller.data().diagnostic_calls + 1;
            let length = length as u32 as usize;
            if calls > MAX_DIAGNOSTIC_CALLS || length > 256 || caller.data().diagnostic_bytes + length > MAX_DIAGNOSTIC_BYTES {
                return Err(wasmtime::Error::msg("IMPORT_LIMIT"));
            }
            let memory = caller.get_export("memory").and_then(|m| m.into_memory())
                .ok_or_else(|| wasmtime::Error::msg("ABI_MISMATCH"))?;
            let mut scratch = vec![0u8; length];
            memory.read(&caller, pointer as u32 as usize, &mut scratch).map_err(|e| wasmtime::Error::msg(e.to_string()))?;
            let state = caller.data_mut();
            state.diagnostic_calls = calls;
            state.diagnostic_bytes += length;
            state.diagnostics.push(String::from_utf8_lossy(&scratch).into_owned());
            Ok(0)
        })?;
        let instance = linker.instantiate(&mut store, &module)?;
        let memory = instance.get_memory(&mut store, "memory").ok_or_else(|| anyhow!("ABI_MISMATCH"))?;
        let started = Instant::now();
        let alloc = instance.get_typed_func::<i32, i32>(&mut store, "arex_alloc")?;
        let pointer = alloc.call(&mut store, input.len() as i32)?;
        memory.write(&mut store, pointer as u32 as usize, input).context("MEMORY_LIMIT")?;
        let function = instance.get_typed_func::<(i32, i32), i64>(&mut store, export)?;
        let packed = function.call(&mut store, (pointer, input.len() as i32)).map_err(|error| {
            let fuel_left = store.get_fuel().unwrap_or(0);
            if fuel_left == 0 { anyhow!("{export} ran out of fuel ({fuel}); the app would fail this call too: {error:#}") }
            else { anyhow!("{export} trapped: {error:#}") }
        })? as u64;
        let (out_ptr, out_len) = ((packed >> 32) as usize, (packed as u32) as usize);
        ensure!(out_len <= max_output, "{export} returned {out_len} bytes, above the host limit of {max_output}");
        ensure!(out_ptr + out_len <= memory.data_size(&store), "MEMORY_LIMIT");
        let mut output = vec![0u8; out_len];
        memory.read(&store, out_ptr, &mut output)?;
        let free = instance.get_typed_func::<(i32, i32), ()>(&mut store, "arex_free")?;
        free.call(&mut store, (pointer, input.len() as i32))?;
        let used = fuel - store.get_fuel()?;
        let metrics = format!(
            "{export}: {:.1} ms guest, {:.1} ms compile, fuel {:.1}M of {:.0}M, input {} B, output {} B{}",
            started.elapsed().as_secs_f64() * 1000.0,
            compile.as_secs_f64() * 1000.0,
            used as f64 / 1e6,
            fuel as f64 / 1e6,
            input.len(),
            out_len,
            if store.data().diagnostics.is_empty() { String::new() }
            else { format!(", guest says: {}", store.data().diagnostics.join(" | ")) },
        );
        Ok((output, metrics))
    }
}
