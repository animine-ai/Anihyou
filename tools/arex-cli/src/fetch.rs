//! Fetching as the app does it: GET over HTTPS only, the app's User-Agent, no compression, no cookies, redirects
//! followed by hand and only to granted hosts, 2 MiB per body. The transfer itself goes through curl so the tool needs
//! no TLS stack of its own and honours the machine's proxy and CA settings.
use anyhow::{Context, Result, bail, ensure};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{fs, path::Path, process::Command};

const USER_AGENT: &str = "AnimetrackerExtension/1";
const MAX_BODY_BYTES: usize = 2 * 1024 * 1024;
const MAX_REDIRECTS: usize = 5;

pub struct Fetched {
    pub http_status: Option<u16>,
    pub final_url: Option<String>,
    pub body: Option<String>,
    skipped: bool,
}

impl Fetched {
    pub fn skipped() -> Self {
        Self { http_status: None, final_url: None, body: None, skipped: true }
    }

    pub fn label(&self) -> String {
        match (self.skipped, self.http_status) {
            (true, _) => "skipped".into(),
            (_, Some(code)) => format!("HTTP {code}"),
            _ => "failed".into(),
        }
    }

    /// The envelope the host hands the guest: a 2xx body with its hash, or a failure without a body.
    pub fn envelope(&self, request_id: &str, role: Option<&str>) -> Value {
        let ok = self.http_status.is_some_and(|c| (200..300).contains(&c)) && self.body.is_some();
        let status = if self.skipped { "CANCELLED" } else if ok { "OK" } else { "TRANSPORT_FAILURE" };
        let body = if ok { self.body.clone() } else { None };
        let hash = body.as_ref().map(|b| hex(&Sha256::digest(b.as_bytes())));
        let mut value = json!({
            "requestId": request_id,
            "status": status,
            "httpStatus": self.http_status,
            "finalUrl": self.final_url,
            "bodyUtf8": body,
            "sourceHash": hash,
        });
        if let Some(role) = role {
            value["sourceRole"] = json!(role);
        }
        value
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn fixture(url: &str, file: &Path) -> Result<Fetched> {
    let body = fs::read_to_string(file).with_context(|| format!("fixture {}", file.display()))?;
    ensure!(body.len() <= MAX_BODY_BYTES, "fixture {} is above the 2 MiB body limit", file.display());
    Ok(Fetched { http_status: Some(200), final_url: Some(url.to_owned()), body: Some(body), skipped: false })
}

pub fn live(url: &str, hosts: &[String]) -> Result<Fetched> {
    let scratch = std::env::temp_dir().join(format!("arex-cli-{}", std::process::id()));
    fs::create_dir_all(&scratch)?;
    let body_file = scratch.join("body");
    let mut current = url.to_owned();
    for _ in 0..=MAX_REDIRECTS {
        let output = Command::new("curl")
            .args(["-sS", "--proto", "=https", "--max-redirs", "0", "--max-time", "20"])
            .args(["-H", "Accept-Encoding: identity", "-A", USER_AGENT, "-b", "", "--max-filesize"])
            .arg(MAX_BODY_BYTES.to_string())
            .arg("-o").arg(&body_file)
            .args(["-w", "%{http_code} %{redirect_url}", &current])
            .output()
            .context("run curl")?;
        if !output.status.success() {
            eprintln!("       curl: {}", String::from_utf8_lossy(&output.stderr).trim());
            return Ok(Fetched { http_status: None, final_url: Some(current), body: None, skipped: false });
        }
        let line = String::from_utf8_lossy(&output.stdout).into_owned();
        let (code, location) = line.split_once(' ').unwrap_or((line.as_str(), ""));
        let code: u16 = code.trim().parse().context("curl status")?;
        if matches!(code, 301 | 302 | 303 | 307 | 308) {
            let next = location.trim().to_owned();
            let host = next.strip_prefix("https://").and_then(|r| r.split('/').next()).unwrap_or_default();
            if next.is_empty() || !hosts.iter().any(|h| h == host) {
                eprintln!("       redirect to {next:?} refused: not a granted https host");
                return Ok(Fetched { http_status: Some(code), final_url: Some(current), body: None, skipped: false });
            }
            current = next;
            continue;
        }
        let bytes = fs::read(&body_file).unwrap_or_default();
        let _ = fs::remove_dir_all(&scratch);
        let body = String::from_utf8(bytes).ok();
        if body.is_none() {
            eprintln!("       body is not UTF-8; the host would refuse it");
        }
        return Ok(Fetched { http_status: Some(code), final_url: Some(current), body, skipped: false });
    }
    bail!("more than {MAX_REDIRECTS} redirects from {url}")
}

/// UTC now as `YYYY-MM-DDTHH:MM:SSZ`, without a date crate.
pub fn now_iso() -> String {
    let secs = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0);
    let (days, rem) = (secs.div_euclid(86_400), secs.rem_euclid(86_400));
    // Howard Hinnant's civil_from_days.
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = doy - (153 * mp + 2) / 5 + 1;
    let month = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = yoe + era * 400 + i64::from(month <= 2);
    format!("{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}Z", rem / 3600, rem % 3600 / 60, rem % 60)
}
