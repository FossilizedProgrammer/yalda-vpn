//! Embedded Concord core, profile/node lifecycle and persistent settings.

use std::collections::{HashMap, HashSet, VecDeque};
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use concord_api::{ControlOptions, ControlService, EventBus, LogBridge, Origin};
use concord_engine::{Engine, EngineConfig, HostProfile};
use concord_platform::NativePlatform;
use concord_proto::types::{
    ApplySetup, ApplySource, ConfigApplyParams, CoreInitParams, DelayTestParams, Empty,
    ProxyGroups, ProxySelectParams, RuleList,
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tracing_subscriber::layer::SubscriberExt;
use tracing_subscriber::util::SubscriberInitExt;

use crate::i18n::{self, norm_lang};
use crate::killswitch;
use crate::profile;

pub const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

const PROFILE_MAX_AGE_MS: u64 = 6 * 60 * 60 * 1000;
const BAD_RESET_MS: u64 = 24 * 60 * 60 * 1000;
const TEST_URL: &str = "https://www.gstatic.com/generate_204";
/// A node must download at least this many kilobytes per second to count as
/// usable: a low ping alone says nothing about real traffic.
const MIN_NODE_KB_PER_SEC: u32 = 40;
const SPEED_MAX_BYTES: u64 = 1_000_000;
const SPEED_BUDGET: Duration = Duration::from_secs(4);
const SITE_TIMEOUT: Duration = Duration::from_secs(8);
/// Speed endpoints, tried in order; the fastest answer wins.
const SPEED_URLS: [&str; 3] = [
    "https://speed.cloudflare.com/__down?bytes=1000000",
    "https://cachefly.cachefly.net/1mb.test",
    "https://proof.ovh.net/files/1Mb.dat",
];
const YOUTUBE_URL: &str = "https://www.youtube.com/generate_204";
/// Facebook answers on several hosts; one of them is enough.
const FACEBOOK_URLS: [&str; 2] = ["https://www.facebook.com/", "https://m.facebook.com/"];

pub const DEFAULT_URLS: [&str; 8] = [
    "https://raw.githubusercontent.com/rekt0ro/ProxyRift/main/subscriptions/light-clash.yaml",
    "https://thordata.github.io/awesome-free-proxy-list/data/clash/all.yaml",
    "https://raw.githubusercontent.com/looomix/Node-Configs/main/configs/clash/fast.yaml",
    "https://raw.githubusercontent.com/zhuhaiuk/free-nodes/main/clash_config.yaml",
    "https://raw.githubusercontent.com/lemonnova/free-clash-nodes/main/clash.yaml",
    "https://raw.githubusercontent.com/passionsu-su/free-nodes/main/clash/cn.yaml",
    "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/clash.yaml",
    "https://raw.githubusercontent.com/Komeiji6/Clash-config/main/cmfa-merged-config.yaml",
];

const BUILTIN_PROXIES: [&str; 7] = [
    "DIRECT",
    "REJECT",
    "REJECT-DROP",
    "PASS",
    "COMPATIBLE",
    "REJECT-TINYGIF",
    "REJECT-DROP",
];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConnState {
    Disconnected,
    Connecting,
    Connected,
    Error,
}

#[derive(Clone, Debug)]
pub enum Detail {
    Key(&'static str),
    Raw(String),
    Test { done: usize, total: usize },
    Connected { ip: Option<String>, country: Option<String> },
}

impl Detail {
    fn render(&self, lang: &str) -> String {
        match self {
            Detail::Key(key) => i18n::t(lang, key),
            Detail::Raw(text) => text.clone(),
            Detail::Test { done, total } => i18n::testing_node(lang, *done, *total),
            Detail::Connected { ip, country } => match (ip, country) {
                (Some(ip), Some(country)) if !country.is_empty() => {
                    i18n::connected_ip_country(lang, ip, country)
                }
                (Some(ip), _) => i18n::connected_ip(lang, ip),
                _ => i18n::t(lang, "detail_connected"),
            },
        }
    }
}

#[derive(Clone, Debug)]
pub struct Snapshot {
    pub state: ConnState,
    pub detail: String,
    pub lang: String,
    pub node: String,
    pub socks_port: u16,
    pub http_port: u16,
    pub share_lan: bool,
    pub auto_reconnect: bool,
    pub mute_sound: bool,
    pub vpn_mode: bool,
    pub kill_switch: bool,
    pub split_enabled: bool,
    pub split_routes: Vec<String>,
    pub split_apps: Vec<String>,
    pub profile_urls: Vec<String>,
    pub disabled_urls: Vec<String>,
    pub lan_ip: String,
    pub logs: Vec<String>,
    pub home: String,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
struct Store {
    lang: String,
    socks_port: u16,
    http_port: u16,
    share_lan: bool,
    auto_reconnect: bool,
    mute_connect_sound: bool,
    vpn_mode: bool,
    kill_switch: bool,
    split_enabled: bool,
    split_routes: Vec<String>,
    split_apps: Vec<String>,
    profile_urls: Vec<String>,
    #[serde(default)]
    disabled_urls: Vec<String>,
    bad_nodes: Vec<String>,
    bad_nodes_at: u64,
    bad_profiles: Vec<String>,
    bad_profiles_at: u64,
    last_node: String,
    last_ip: String,
    last_country: String,
    fetched_at: u64,
    profile_sha: String,
    profile_url: String,
    update_pending: bool,
}

impl Default for Store {
    fn default() -> Self {
        Store {
            lang: "en".into(),
            socks_port: 1080,
            http_port: 8080,
            share_lan: false,
            auto_reconnect: false,
            mute_connect_sound: false,
            vpn_mode: false,
            kill_switch: false,
            split_enabled: false,
            split_routes: Vec::new(),
            split_apps: Vec::new(),
            profile_urls: DEFAULT_URLS.iter().map(|s| (*s).to_string()).collect(),
            disabled_urls: Vec::new(),
            bad_nodes: Vec::new(),
            bad_nodes_at: 0,
            bad_profiles: Vec::new(),
            bad_profiles_at: 0,
            last_node: String::new(),
            last_ip: String::new(),
            last_country: String::new(),
            fetched_at: 0,
            profile_sha: String::new(),
            profile_url: String::new(),
            update_pending: false,
        }
    }
}

struct UiState {
    state: ConnState,
    detail: Detail,
    node: String,
    ip: String,
    country: String,
    logs: VecDeque<String>,
}

struct Life {
    attempt: u64,
    want: bool,
}

pub struct Shared {
    home: PathBuf,
    store: Mutex<Store>,
    ui: Mutex<UiState>,
    life: Mutex<Life>,
    runtime: Arc<tokio::runtime::Runtime>,
    control: Arc<concord_api::Control>,
    client: reqwest::blocking::Client,
    health_failures: Mutex<u32>,
}

pub struct Backend {
    shared: Arc<Shared>,
    tx: Sender<Command>,
    worker: Mutex<Option<JoinHandle<()>>>,
}

enum Command {
    Connect { attempt: u64, skip_node: bool, skip_profile: bool },
    Disconnect { attempt: u64 },
    Quit,
}

enum FlowError {
    Cancelled,
    Failed(String),
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// Turns user input into a stored profile source: an http(s) URL or a
/// `file://` URL for an existing local file.
fn normalize_source(input: &str) -> Option<String> {
    let text = input.trim();
    if text.is_empty() {
        return None;
    }
    if text.starts_with("http://") || text.starts_with("https://") {
        return Some(text.to_string());
    }
    let raw = text.strip_prefix("file://").unwrap_or(text);
    let canonical = fs::canonicalize(PathBuf::from(raw)).ok()?;
    if !canonical.is_file() {
        return None;
    }
    let mut display = canonical.to_string_lossy().into_owned();
    if let Some(stripped) = display.strip_prefix(r"\\?\") {
        display = stripped.to_string();
    }
    Some(format!("file://{display}"))
}

fn valid_port(v: u16) -> bool {
    v >= 1024
}

/// Turns an app name or an app path into a process name for split tunneling.
fn normalize_app_name(input: &str) -> Option<String> {
    let text = input.trim().trim_matches('"');
    if text.is_empty() {
        return None;
    }
    let name = text
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or(text)
        .trim()
        .to_string();
    if name.is_empty()
        || name.len() > 128
        || name.contains([',', '\n', '\r'])
        || name == "."
        || name == ".."
    {
        return None;
    }
    Some(name)
}

/// Whether this process may open a TUN device and change the routing table.
#[cfg(unix)]
#[allow(unsafe_code, reason = "geteuid takes no arguments and cannot fail")]
fn is_elevated() -> bool {
    // SAFETY: see the allow above.
    unsafe { libc::geteuid() == 0 }
}

#[cfg(windows)]
fn is_elevated() -> bool {
    concord_platform::HomeDir::process_is_elevated()
}

fn config_home() -> PathBuf {
    if let Ok(home) = std::env::var("YALDA_HOME")
        && !home.trim().is_empty()
    {
        return PathBuf::from(home);
    }
    let base = std::env::var_os("HOME")
        .or_else(|| std::env::var_os("USERPROFILE"))
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."));
    base.join(".config").join("yalda")
}

impl Shared {
    fn t(&self, key: &str) -> String {
        let lang = self.store.lock().map(|s| s.lang.clone()).unwrap_or_else(|_| "en".into());
        i18n::t(&lang, key)
    }

    fn current(&self, attempt: u64) -> bool {
        self.life
            .lock()
            .map(|l| l.attempt == attempt && l.want)
            .unwrap_or(false)
    }

    fn check(&self, attempt: u64) -> Result<(), FlowError> {
        if self.current(attempt) {
            Ok(())
        } else {
            Err(FlowError::Cancelled)
        }
    }

    fn log(&self, level: &str, message: &str) {
        let secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let stamp = format!(
            "{:02}:{:02}:{:02}",
            (secs / 3600) % 24,
            (secs / 60) % 60,
            secs % 60
        );
        let line = format!("[{stamp}] {level} {message}");
        eprintln!("{line}");
        if let Ok(mut ui) = self.ui.lock() {
            ui.logs.push_back(line);
            while ui.logs.len() > 600 {
                ui.logs.pop_front();
            }
        }
    }

    fn set_detail(&self, detail: Detail) {
        if let Ok(mut ui) = self.ui.lock() {
            ui.detail = detail;
        }
    }

    fn set_state(&self, state: ConnState, detail: Detail) {
        if let Ok(mut ui) = self.ui.lock() {
            ui.state = state;
            ui.detail = detail;
            if state != ConnState::Connected {
                ui.node.clear();
                ui.ip.clear();
                ui.country.clear();
            }
        }
    }

    fn save_store(&self) {
        let path = self.home.join("state.json");
        let Ok(text) = serde_json::to_string_pretty(&*self.store.lock().unwrap()) else {
            return;
        };
        let tmp = self.home.join("state.json.tmp");
        if fs::write(&tmp, text).is_ok() {
            let _ = fs::rename(&tmp, &path);
        }
    }

    fn bad_nodes(&self) -> HashSet<String> {
        let mut store = self.store.lock().unwrap();
        let now = now_ms();
        if store.bad_nodes_at > 0 && now.saturating_sub(store.bad_nodes_at) > BAD_RESET_MS {
            store.bad_nodes.clear();
            store.bad_nodes_at = 0;
            drop(store);
            self.save_store();
            return HashSet::new();
        }
        store.bad_nodes.iter().cloned().collect()
    }

    fn mark_bad_node(&self, node: &str) {
        let node = node.trim();
        if node.is_empty() {
            return;
        }
        let mut store = self.store.lock().unwrap();
        if store.bad_nodes.iter().any(|n| n == node) {
            return;
        }
        store.bad_nodes.push(node.to_string());
        store.bad_nodes_at = now_ms();
        drop(store);
        self.save_store();
    }

    fn bad_profiles(&self) -> HashSet<String> {
        let mut store = self.store.lock().unwrap();
        let now = now_ms();
        if store.bad_profiles_at > 0 && now.saturating_sub(store.bad_profiles_at) > BAD_RESET_MS {
            store.bad_profiles.clear();
            store.bad_profiles_at = 0;
            drop(store);
            self.save_store();
            return HashSet::new();
        }
        store.bad_profiles.iter().cloned().collect()
    }

    fn mark_bad_profile(&self, url: &str) {
        let url = url.trim();
        if url.is_empty() {
            return;
        }
        let mut store = self.store.lock().unwrap();
        if store.bad_profiles.iter().any(|u| u == url) {
            return;
        }
        store.bad_profiles.push(url.to_string());
        store.bad_profiles_at = now_ms();
        drop(store);
        self.save_store();
    }
}

impl Backend {
    pub fn new() -> Result<Arc<Self>, String> {
        let home = config_home();
        fs::create_dir_all(&home).map_err(|e| format!("{}: {e}", home.display()))?;
        let store_path = home.join("state.json");
        let mut store: Store = fs::read_to_string(&store_path)
            .ok()
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or_default();
        store.lang = norm_lang(&store.lang).to_string();
        if !valid_port(store.socks_port) {
            store.socks_port = 1080;
        }
        if !valid_port(store.http_port) || store.http_port == store.socks_port {
            store.http_port = if store.socks_port == 8080 { 8081 } else { 8080 };
        }
        if store.profile_urls.is_empty()
            || store.profile_urls
                == vec![
                    "https://raw.githubusercontent.com/zhuhaiuk/free-nodes/main/clash_config.yaml".to_string(),
                    "https://raw.githubusercontent.com/lemonnova/free-clash-nodes/main/clash.yaml".to_string(),
                    "https://raw.githubusercontent.com/passionsu-su/free-nodes/main/clash/cn.yaml".to_string(),
                    "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/clash.yaml".to_string(),
                    "https://raw.githubusercontent.com/Komeiji6/Clash-config/main/cmfa-merged-config.yaml".to_string(),
                ]
            || store.profile_urls
                == vec![
                    "https://raw.githubusercontent.com/passionsu-su/free-nodes/main/clash/cn.yaml".to_string(),
                    "https://raw.githubusercontent.com/lemonnova/free-clash-nodes/main/clash.yaml".to_string(),
                    "https://raw.githubusercontent.com/zhuhaiuk/free-nodes/main/clash_config.yaml".to_string(),
                    "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/clash.yaml".to_string(),
                    "https://raw.githubusercontent.com/Komeiji6/Clash-config/main/cmfa-merged-config.yaml".to_string(),
                ]
        {
            store.profile_urls = DEFAULT_URLS.iter().map(|s| (*s).to_string()).collect();
        }
        store.disabled_urls.retain(|u| store.profile_urls.contains(u));
        killswitch::clear();

        let workers = thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(2)
            .clamp(1, 8);
        let runtime = Arc::new(
            tokio::runtime::Builder::new_multi_thread()
                .worker_threads(workers)
                .enable_all()
                .build()
                .map_err(|e| format!("runtime: {e}"))?,
        );
        let bus = EventBus::new();
        let control = {
            let _entered = runtime.enter();
            let engine = Engine::new(EngineConfig {
                sink: bus.clone(),
                host: HostProfile::native(),
                platform: Arc::new(NativePlatform::new()),
            });
            concord_api::Control::new(
                engine,
                bus.clone(),
                ControlOptions {
                    privileged: is_elevated(),
                    capabilities: Vec::new(),
                    build: APP_VERSION.to_owned(),
                    profile_controller: false,
                },
            )
        };
        let _ = tracing_subscriber::registry()
            .with(LogBridge::new(bus.gate().clone(), bus.clone(), false))
            .try_init();
        runtime
            .block_on(control.core_init(CoreInitParams {
                home: home.to_string_lossy().into_owned(),
                sdk_int: None,
            }))
            .map_err(|e| format!("core init: {e}"))?;

        let client = reqwest::blocking::Client::builder()
            .no_proxy()
            .redirect(reqwest::redirect::Policy::limited(8))
            .timeout(Duration::from_secs(30))
            .connect_timeout(Duration::from_secs(15))
            .user_agent("YaldaVPN/1.2")
            .build()
            .map_err(|e| format!("http client: {e}"))?;

        let shared = Arc::new(Shared {
            home: home.clone(),
            store: Mutex::new(store),
            ui: Mutex::new(UiState {
                state: ConnState::Disconnected,
                detail: Detail::Key("detail_disconnected"),
                node: String::new(),
                ip: String::new(),
                country: String::new(),
                logs: VecDeque::new(),
            }),
            life: Mutex::new(Life { attempt: 0, want: false }),
            runtime,
            control,
            client,
            health_failures: Mutex::new(0),
        });

        let (tx, rx) = mpsc::channel();
        let worker_shared = Arc::clone(&shared);
        let worker = thread::Builder::new()
            .name("yalda-worker".into())
            .spawn(move || worker_loop(worker_shared, rx))
            .map_err(|e| format!("worker: {e}"))?;

        let monitor_weak = Arc::downgrade(&shared);
        let monitor_tx = tx.clone();
        let _ = thread::Builder::new()
            .name("yalda-monitor".into())
            .spawn(move || monitor_loop(monitor_weak, monitor_tx));

        let backend = Arc::new(Backend {
            shared,
            tx,
            worker: Mutex::new(Some(worker)),
        });
        backend.shared.save_store();
        backend
            .shared
            .log("INFO", &format!("Yalda desktop {} started; home {}", APP_VERSION, home.display()));
        Ok(backend)
    }

    pub fn snapshot(&self) -> Snapshot {
        let store = self.shared.store.lock().unwrap().clone();
        let ui = self.shared.ui.lock().unwrap();
        let lan_ip = if store.share_lan {
            profile::lan_ip().unwrap_or_default()
        } else {
            String::new()
        };
        let logs = ui.logs.iter().cloned().collect();
        Snapshot {
            state: ui.state,
            detail: ui.detail.render(&store.lang),
            lang: store.lang.clone(),
            node: ui.node.clone(),
            socks_port: store.socks_port,
            http_port: store.http_port,
            share_lan: store.share_lan,
            auto_reconnect: store.auto_reconnect,
            mute_sound: store.mute_connect_sound,
            vpn_mode: store.vpn_mode,
            kill_switch: store.kill_switch,
            split_enabled: store.split_enabled,
            split_routes: store.split_routes.clone(),
            split_apps: store.split_apps.clone(),
            profile_urls: store.profile_urls.clone(),
            disabled_urls: store.disabled_urls.clone(),
            lan_ip,
            logs,
            home: self.shared.home.to_string_lossy().into_owned(),
        }
    }

    pub fn connect(&self, skip_node: bool, skip_profile: bool) {
        let attempt = {
            let mut life = self.shared.life.lock().unwrap();
            life.attempt += 1;
            life.want = true;
            life.attempt
        };
        let detail_key = if skip_node {
            "detail_finding_node"
        } else if skip_profile {
            "detail_downloading"
        } else {
            "detail_preparing"
        };
        self.shared.set_state(ConnState::Connecting, Detail::Key(detail_key));
        let _ = self.tx.send(Command::Connect {
            attempt,
            skip_node,
            skip_profile,
        });
    }

    pub fn disconnect(&self) {
        let attempt = {
            let mut life = self.shared.life.lock().unwrap();
            life.attempt += 1;
            life.want = false;
            life.attempt
        };
        self.shared
            .set_state(ConnState::Disconnected, Detail::Key("detail_disconnecting"));
        let _ = self.tx.send(Command::Disconnect { attempt });
    }

    pub fn skip_node(&self) {
        self.connect(true, false);
    }

    pub fn skip_profile(&self) {
        self.connect(false, true);
    }

    pub fn set_lang(&self, lang: &str) {
        let lang = norm_lang(lang).to_string();
        self.shared.store.lock().unwrap().lang = lang;
        self.shared.save_store();
    }

    pub fn set_ports(&self, socks: u16, http: u16) -> Result<(), String> {
        let lang = self.shared.store.lock().unwrap().lang.clone();
        if !valid_port(socks) || !valid_port(http) || socks == http {
            return Err(i18n::t(&lang, "port_invalid"));
        }
        {
            let mut store = self.shared.store.lock().unwrap();
            store.socks_port = socks;
            store.http_port = http;
        }
        self.shared.save_store();
        Ok(())
    }

    pub fn set_share_lan(&self, value: bool) {
        self.shared.store.lock().unwrap().share_lan = value;
        self.shared.save_store();
    }

    pub fn set_auto_reconnect(&self, value: bool) {
        self.shared.store.lock().unwrap().auto_reconnect = value;
        self.shared.save_store();
    }

    pub fn set_mute_connect_sound(&self, value: bool) {
        {
            let mut store = self.shared.store.lock().unwrap();
            store.mute_connect_sound = value;
        }
        self.shared.save_store();
    }

    pub fn set_kill_switch(&self, value: bool) {
        self.shared.store.lock().unwrap().kill_switch = value;
        self.shared.save_store();
        if !value {
            killswitch::clear();
        }
    }

    pub fn set_split_enabled(&self, value: bool) {
        self.shared.store.lock().unwrap().split_enabled = value;
        self.shared.save_store();
    }

    pub fn set_split_routes(&self, input: &str) -> Result<(), String> {
        let lang = self.shared.store.lock().unwrap().lang.clone();
        let routes =
            profile::parse_cidr_list(input).map_err(|_| i18n::t(&lang, "split_invalid"))?;
        self.shared.store.lock().unwrap().split_routes = routes;
        self.shared.save_store();
        Ok(())
    }

    /// Adds one app (process name) to the split-tunnel exclusion list.
    pub fn add_split_app(&self, input: &str) -> Result<(), String> {
        let lang = self.shared.store.lock().unwrap().lang.clone();
        let name = normalize_app_name(input)
            .ok_or_else(|| i18n::t(&lang, "split_app_invalid"))?;
        {
            let mut store = self.shared.store.lock().unwrap();
            if store
                .split_apps
                .iter()
                .any(|app| app.eq_ignore_ascii_case(&name))
            {
                return Err(i18n::t(&lang, "split_app_duplicate"));
            }
            store.split_apps.push(name);
        }
        self.shared.save_store();
        Ok(())
    }

    pub fn set_split_apps(&self, apps: Vec<String>) -> Result<(), String> {
        let lang = self.shared.store.lock().unwrap().lang.clone();
        let mut cleaned: Vec<String> = Vec::new();
        for app in apps {
            let name = normalize_app_name(&app)
                .ok_or_else(|| i18n::t(&lang, "split_app_invalid"))?;
            if !cleaned.iter().any(|a| a.eq_ignore_ascii_case(&name)) {
                cleaned.push(name);
            }
        }
        self.shared.store.lock().unwrap().split_apps = cleaned;
        self.shared.save_store();
        Ok(())
    }

    pub fn set_vpn_mode(&self, value: bool) {
        {
            let mut store = self.shared.store.lock().unwrap();
            store.vpn_mode = value;
        }
        self.shared.save_store();
        if !value {
            killswitch::clear();
        }
        let connected = self
            .shared
            .ui
            .lock()
            .map(|ui| ui.state == ConnState::Connected)
            .unwrap_or(false);
        if connected {
            self.connect(false, false);
        }
    }

    /// Adds one profile source (http/https URL or local YAML file path).
    /// A source that is already in the list is rejected without changes.
    pub fn add_url(&self, input: &str) -> Result<(), String> {
        let lang = self.shared.store.lock().unwrap().lang.clone();
        let source = normalize_source(input).ok_or_else(|| i18n::t(&lang, "url_invalid"))?;
        {
            let mut store = self.shared.store.lock().unwrap();
            if store.profile_urls.iter().any(|url| url == &source) {
                return Err(i18n::t(&lang, "url_duplicate"));
            }
            store.profile_urls.insert(0, source.clone());
            store.disabled_urls.retain(|u| u != &source);
            store.fetched_at = 0;
            store.profile_sha.clear();
            store.profile_url.clear();
            store.update_pending = true;
            store.bad_profiles.clear();
            store.bad_profiles_at = 0;
        }
        self.shared.save_store();
        Ok(())
    }

    pub fn set_urls(&self, urls: Vec<String>) -> Result<(), String> {
        let lang = self.shared.store.lock().unwrap().lang.clone();
        let cleaned: Vec<String> = urls
            .into_iter()
            .map(|u| u.trim().to_string())
            .filter(|u| !u.is_empty())
            .collect();
        let mut seen: HashSet<&str> = HashSet::new();
        for url in &cleaned {
            if !url.starts_with("http://")
                && !url.starts_with("https://")
                && !url.starts_with("file://")
            {
                return Err(i18n::t(&lang, "url_invalid"));
            }
            if !seen.insert(url.as_str()) {
                return Err(i18n::t(&lang, "url_duplicate"));
            }
        }
        let changed = {
            let mut store = self.shared.store.lock().unwrap();
            if store.profile_urls == cleaned {
                false
            } else {
                let old = store.profile_urls.clone();
                // Newly added URLs go first, so a new subscription is used first.
                let mut ordered: Vec<String> = cleaned
                    .iter()
                    .filter(|url| !old.contains(*url))
                    .cloned()
                    .collect();
                for url in &cleaned {
                    if old.contains(url) {
                        ordered.push(url.clone());
                    }
                }
                store.profile_urls = ordered;
                let urls = store.profile_urls.clone();
                store.disabled_urls.retain(|u| urls.contains(u));
                store.fetched_at = 0;
                store.profile_sha.clear();
                store.profile_url.clear();
                store.update_pending = true;
                store.bad_profiles.clear();
                store.bad_profiles_at = 0;
                true
            }
        };
        if changed {
            self.shared.save_store();
        }
        Ok(())
    }

    /// Restores the profile URL list to its built-in defaults, discarding any
    /// addresses the user added.
    pub fn reset_urls(&self) {
        {
            let mut store = self.shared.store.lock().unwrap();
            store.profile_urls = DEFAULT_URLS.iter().map(|s| (*s).to_string()).collect();
            store.disabled_urls.clear();
            store.fetched_at = 0;
            store.profile_sha.clear();
            store.profile_url.clear();
            store.update_pending = true;
            store.bad_profiles.clear();
            store.bad_profiles_at = 0;
        }
        self.shared.save_store();
    }

    /// Checks or unchecks one profile source. Only checked sources are used.
    pub fn set_url_enabled(&self, url: &str, enabled: bool) {
        let url = url.trim();
        if url.is_empty() {
            return;
        }
        {
            let mut store = self.shared.store.lock().unwrap();
            if !store.profile_urls.iter().any(|u| u == url) {
                return;
            }
            if enabled {
                store.disabled_urls.retain(|u| u != url);
            } else if !store.disabled_urls.iter().any(|u| u == url) {
                store.disabled_urls.push(url.to_string());
            }
        }
        self.shared.save_store();
    }

    pub fn clear_logs(&self) {
        if let Ok(mut ui) = self.shared.ui.lock() {
            ui.logs.clear();
        }
    }

    pub fn quit(&self) {
        let _ = self.tx.send(Command::Quit);
    }
}

impl Drop for Backend {
    fn drop(&mut self) {
        self.quit();
        if let Ok(mut worker) = self.worker.lock() {
            if let Some(handle) = worker.take() {
                let _ = handle.join();
            }
        }
    }
}

fn proxy_client(http_port: u16, timeout: Duration) -> Option<reqwest::blocking::Client> {
    let proxy = reqwest::Proxy::all(format!("http://127.0.0.1:{http_port}")).ok()?;
    reqwest::blocking::Client::builder()
        .proxy(proxy)
        .timeout(timeout)
        .connect_timeout(timeout)
        .user_agent("YaldaVPN/1.2")
        .build()
        .ok()
}

fn probe_proxy(http_port: u16) -> bool {
    let Some(client) = proxy_client(http_port, Duration::from_secs(6)) else {
        return false;
    };
    client
        .get(TEST_URL)
        .send()
        .map(|r| r.status().is_success())
        .unwrap_or(false)
}

/// Kilo bytes per second downloaded through the node within the budget.
fn measure_speed(http_port: u16, url: &str) -> u32 {
    let Some(client) = proxy_client(http_port, SPEED_BUDGET) else {
        return 0;
    };
    let start = Instant::now();
    let Ok(mut response) = client.get(url).send() else {
        return 0;
    };
    if !response.status().is_success() {
        return 0;
    }
    let mut buf = vec![0u8; 16 * 1024];
    let mut total: u64 = 0;
    while total < SPEED_MAX_BYTES && start.elapsed() < SPEED_BUDGET {
        match response.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => total += n as u64,
            Err(_) => break,
        }
    }
    let secs = start.elapsed().as_secs_f64().max(0.001);
    (total as f64 / 1024.0 / secs) as u32
}

/// The first endpoint that reaches the usable speed is enough; otherwise the
/// fastest answer stands. This keeps a slow node from costing every timeout.
fn best_speed(http_port: u16) -> u32 {
    let mut best = 0;
    for url in SPEED_URLS {
        best = best.max(measure_speed(http_port, url));
        if best >= MIN_NODE_KB_PER_SEC {
            break;
        }
    }
    best
}

fn site_ok(http_port: u16, urls: &[&str]) -> bool {
    let Some(client) = proxy_client(http_port, SITE_TIMEOUT) else {
        return false;
    };
    urls.iter().any(|url| {
        client
            .get(*url)
            .send()
            .map(|r| r.status().as_u16() < 400)
            .unwrap_or(false)
    })
}

#[derive(Clone, Copy, Debug, Default)]
struct NodeCheck {
    kb_per_sec: u32,
    youtube: bool,
    facebook: bool,
}

impl NodeCheck {
    /// A node is usable only when it really moves data and opens the sites the
    /// user cares about. A good ping with no download speed is rejected.
    fn usable(&self) -> bool {
        self.kb_per_sec >= MIN_NODE_KB_PER_SEC && self.youtube && self.facebook
    }

    fn summary(&self) -> String {
        format!(
            "{} KB/s, youtube={}, facebook={}",
            self.kb_per_sec, self.youtube, self.facebook
        )
    }
}

/// Measures download speed and site reachability of the node in use.
fn verify_node(http_port: u16) -> NodeCheck {
    thread::scope(|scope| {
        let speed = scope.spawn(move || best_speed(http_port));
        let youtube = scope.spawn(move || site_ok(http_port, &[YOUTUBE_URL]));
        let facebook = scope.spawn(move || site_ok(http_port, &FACEBOOK_URLS));
        NodeCheck {
            kb_per_sec: speed.join().unwrap_or(0),
            youtube: youtube.join().unwrap_or(false),
            facebook: facebook.join().unwrap_or(false),
        }
    })
}

/// Reconnects after two failed health checks when automatic reconnect is on.
fn monitor_loop(weak: std::sync::Weak<Shared>, tx: Sender<Command>) {
    loop {
        thread::sleep(Duration::from_secs(20));
        let Some(shared) = weak.upgrade() else {
            return;
        };
        let (connected, want, auto_reconnect, http_port) = {
            let state = shared.ui.lock().unwrap().state;
            let life = shared.life.lock().unwrap();
            let store = shared.store.lock().unwrap();
            (
                state == ConnState::Connected,
                life.want,
                store.auto_reconnect,
                store.http_port,
            )
        };
        if !connected || !want || !auto_reconnect {
            if let Ok(mut failures) = shared.health_failures.lock() {
                *failures = 0;
            }
            continue;
        }
        if probe_proxy(http_port) {
            if let Ok(mut failures) = shared.health_failures.lock() {
                *failures = 0;
            }
            continue;
        }
        let failures = {
            let mut guard = shared.health_failures.lock().unwrap();
            *guard += 1;
            *guard
        };
        shared.log(
            "WARNING",
            &format!("proxy health check failed ({failures} consecutive)"),
        );
        if failures < 2 {
            continue;
        }
        *shared.health_failures.lock().unwrap() = 0;
        let last_node = shared.store.lock().unwrap().last_node.clone();
        if !last_node.is_empty() {
            shared.mark_bad_node(&last_node);
        }
        let attempt = {
            let mut life = shared.life.lock().unwrap();
            if !life.want {
                continue;
            }
            life.attempt += 1;
            life.attempt
        };
        shared.log("INFO", "connection lost; auto reconnect");
        shared.set_state(ConnState::Connecting, Detail::Key("detail_reconnecting"));
        let _ = tx.send(Command::Connect {
            attempt,
            skip_node: false,
            skip_profile: false,
        });
    }
}

fn worker_loop(shared: Arc<Shared>, rx: Receiver<Command>) {
    while let Ok(cmd) = rx.recv() {
        match cmd {
            Command::Connect {
                attempt,
                skip_node,
                skip_profile,
            } => {
                if !shared.current(attempt) {
                    continue;
                }
                match run_connect(&shared, attempt, skip_node, skip_profile) {
                    Ok(()) => {}
                    Err(FlowError::Cancelled) => {
                        stop_engine(&shared);
                    }
                    Err(FlowError::Failed(message)) => {
                        if shared.current(attempt) {
                            stop_engine(&shared);
                            let detail = if message.is_empty() {
                                Detail::Key("error_connect")
                            } else {
                                Detail::Raw(message)
                            };
                            shared.set_state(ConnState::Error, detail);
                        }
                    }
                }
            }
            Command::Disconnect { attempt } => {
                stop_engine(&shared);
                killswitch::clear();
                let is_latest = shared
                    .life
                    .lock()
                    .map(|l| l.attempt == attempt && !l.want)
                    .unwrap_or(false);
                if is_latest {
                    shared.set_state(ConnState::Disconnected, Detail::Key("detail_disconnected"));
                }
            }
            Command::Quit => {
                stop_engine(&shared);
                killswitch::clear();
                shared.runtime.block_on(shared.control.shutdown());
                break;
            }
        }
    }
}

fn stop_engine(shared: &Arc<Shared>) {
    let _ = shared.runtime.block_on(shared.control.engine_stop(Empty {}));
}

fn mark_failed(shared: &Arc<Shared>, attempt: u64, message: String) -> FlowError {
    if shared.current(attempt) {
        shared.log("ERROR", &message);
    }
    FlowError::Failed(String::new())
}

fn run_connect(
    shared: &Arc<Shared>,
    attempt: u64,
    skip_node: bool,
    skip_profile: bool,
) -> Result<(), FlowError> {
    stop_engine(shared);
    shared.check(attempt)?;

    if skip_node {
        let node = shared.store.lock().unwrap().last_node.clone();
        if !node.is_empty() {
            shared.mark_bad_node(&node);
            shared.log("INFO", &format!("skipping node: {node}"));
        }
    }
    if skip_profile {
        let url = shared.store.lock().unwrap().profile_url.clone();
        if !url.is_empty() {
            shared.mark_bad_profile(&url);
            shared.log("INFO", &format!("skipping profile: {url}"));
        }
    }

    let (http_port, socks_port, share_lan, vpn_mode, kill_switch, split_routes, split_apps) = {
        let store = shared.store.lock().unwrap();
        let routes = if store.vpn_mode && store.split_enabled {
            store.split_routes.clone()
        } else {
            Vec::new()
        };
        let apps = if store.vpn_mode && store.split_enabled {
            store.split_apps.clone()
        } else {
            Vec::new()
        };
        (
            store.http_port,
            store.socks_port,
            store.share_lan,
            store.vpn_mode,
            store.vpn_mode && store.kill_switch,
            routes,
            apps,
        )
    };
    shared.set_detail(Detail::Key("detail_preparing"));
    if let Err(e) = profile::ensure_geo(&shared.home) {
        shared.log("WARNING", &format!("geodata copy failed: {e}"));
    }
    shared.check(attempt)?;

    if vpn_mode && !is_elevated() {
        let message = shared.t("error_vpn_admin");
        shared.log("ERROR", &message);
        return Err(FlowError::Failed(message));
    }
    if !kill_switch {
        killswitch::clear();
    }
    let raw_path = shared.home.join("profile.raw");
    let mut node: Option<String> = None;
    let mut tried_saved = false;
    let mut downloaded_any = false;
    let mut last_error = String::new();

    if is_profile_fresh(shared, &raw_path) {
        tried_saved = true;
        shared.set_detail(Detail::Key("detail_applying"));
        match apply_profile(
            shared,
            attempt,
            &raw_path,
            http_port,
            socks_port,
            share_lan,
            vpn_mode,
            &split_routes,
            &split_apps,
            kill_switch,
        )? {
            Some(found) => node = Some(found),
            None => shared.log(
                "WARNING",
                "saved profile gave no working node; trying profile sources",
            ),
        }
    }

    if node.is_none() {
        shared.set_detail(Detail::Key("detail_downloading"));
        let store = shared.store.lock().unwrap();
        let urls = store.profile_urls.clone();
        let disabled = store.disabled_urls.clone();
        drop(store);
        let enabled_urls: Vec<String> = urls
            .iter()
            .filter(|u| !disabled.contains(u))
            .cloned()
            .collect();
        if enabled_urls.is_empty() {
            if tried_saved {
                return Err(FlowError::Failed(String::new()));
            }
            return Err(FlowError::Failed(shared.t("urls_empty")));
        }
        let bad = shared.bad_profiles();
        let mut usable: Vec<String> = enabled_urls
            .iter()
            .filter(|u| !bad.contains(*u))
            .cloned()
            .collect();
        if usable.is_empty() {
            usable = enabled_urls;
        }
        for url in usable {
            shared.check(attempt)?;
            shared.log("INFO", &format!("trying profile source: {url}"));
            match profile::load_source(&shared.client, &url) {
                Ok(data) => {
                    let tmp = shared.home.join("profile.raw.tmp");
                    if let Err(e) = fs::write(&tmp, &data) {
                        last_error = format!("save: {e}");
                        shared.log("WARNING", &format!("profile save failed: {e}"));
                        continue;
                    }
                    if fs::rename(&tmp, &raw_path).is_err() {
                        let _ = fs::copy(&tmp, &raw_path);
                        let _ = fs::remove_file(&tmp);
                    }
                    let mut digest = Sha256::new();
                    digest.update(&data);
                    let hash = hex::encode(digest.finalize());
                    {
                        let mut store = shared.store.lock().unwrap();
                        store.fetched_at = now_ms();
                        store.profile_sha = hash;
                        store.profile_url = url.clone();
                        store.update_pending = false;
                    }
                    shared.save_store();
                    downloaded_any = true;
                    shared.log(
                        "INFO",
                        &format!("profile loaded from {url}: {} bytes", data.len()),
                    );
                    shared.check(attempt)?;
                    match apply_profile(
                        shared,
                        attempt,
                        &raw_path,
                        http_port,
                        socks_port,
                        share_lan,
                        vpn_mode,
                        &split_routes,
                        &split_apps,
                        kill_switch,
                    )? {
                        Some(found) => {
                            node = Some(found);
                            break;
                        }
                        None => shared.log(
                            "WARNING",
                            &format!("profile from {url} gave no working node; trying next source"),
                        ),
                    }
                }
                Err(e) => {
                    last_error = e.clone();
                    shared.log("WARNING", &format!("profile source failed {url}: {e}"));
                }
            }
        }
        if node.is_none() && !downloaded_any && !tried_saved {
            let has_raw = fs::metadata(&raw_path).map(|m| m.len() > 32).unwrap_or(false);
            if has_raw {
                shared.log("WARNING", "all profile sources failed; trying the saved profile");
                if let Some(found) = apply_profile(
                    shared,
                    attempt,
                    &raw_path,
                    http_port,
                    socks_port,
                    share_lan,
                    vpn_mode,
                    &split_routes,
                    &split_apps,
                    kill_switch,
                )? {
                    node = Some(found);
                }
            }
        }
        if node.is_none() {
            let has_raw = fs::metadata(&raw_path).map(|m| m.len() > 32).unwrap_or(false);
            if !has_raw && !downloaded_any {
                if !last_error.is_empty() {
                    shared.log("WARNING", &format!("profile download failed: {last_error}"));
                }
                return Err(FlowError::Failed(shared.t("error_no_profile")));
            }
            shared.log("WARNING", "no working node found");
            return Err(FlowError::Failed(String::new()));
        }
    }
    let node = node.unwrap();
    {
        let mut store = shared.store.lock().unwrap();
        store.last_node = node.clone();
    }
    shared.save_store();
    shared.log("INFO", &format!("selected node: {node}"));
    if let Ok(mut ui) = shared.ui.lock() {
        ui.node = node.clone();
    }
    shared.check(attempt)?;

    shared.set_detail(Detail::Key("detail_checking"));
    let (ip, country) = profile::lookup_ip(http_port);
    {
        let mut store = shared.store.lock().unwrap();
        store.last_ip = ip.clone().unwrap_or_default();
        store.last_country = country.clone().unwrap_or_default();
    }
    shared.save_store();
    shared.check(attempt)?;

    if kill_switch {
        match killswitch::apply(&split_routes) {
            Ok(()) => shared.log("INFO", "kill switch rules installed"),
            Err(e) => shared.log("WARNING", &format!("kill switch setup failed: {e}")),
        }
    }

    {
        let mut ui = shared.ui.lock().unwrap();
        ui.state = ConnState::Connected;
        ui.node = node;
        ui.ip = ip.clone().unwrap_or_default();
        ui.country = country.clone().unwrap_or_default();
        ui.detail = Detail::Connected { ip, country };
    }
    shared.log(
        "INFO",
        &format!(
            "local proxy ready: http=127.0.0.1:{http_port}, socks5=127.0.0.1:{socks_port}"
        ),
    );
    if vpn_mode {
        shared.log("INFO", "vpn tunnel ready: all traffic is routed through the core TUN");
    }
    Ok(())
}

fn is_profile_fresh(shared: &Arc<Shared>, raw_path: &Path) -> bool {
    let exists = fs::metadata(raw_path).map(|m| m.len() > 32).unwrap_or(false);
    if !exists {
        return false;
    }
    let store = shared.store.lock().unwrap();
    let now = now_ms();
    if store.fetched_at == 0
        || store.profile_sha.is_empty()
        || store.profile_url.is_empty()
        || profile::is_local_source(&store.profile_url)
        || now.saturating_sub(store.fetched_at) >= PROFILE_MAX_AGE_MS
        || store.update_pending
        || !store.profile_urls.iter().any(|u| u == &store.profile_url)
        || store.disabled_urls.iter().any(|u| u == &store.profile_url)
    {
        return false;
    }
    drop(store);
    !shared.bad_profiles().contains(&shared.store.lock().unwrap().profile_url)
}

fn apply_profile(
    shared: &Arc<Shared>,
    attempt: u64,
    raw_path: &Path,
    http_port: u16,
    socks_port: u16,
    share_lan: bool,
    vpn_mode: bool,
    split_routes: &[String],
    split_apps: &[String],
    kill_switch: bool,
) -> Result<Option<String>, FlowError> {
    let prepared_path = shared.home.join("prepared.yaml");
    if let Err(e) = profile::prepare_profile(
        raw_path,
        &prepared_path,
        http_port,
        socks_port,
        share_lan,
        vpn_mode,
        split_routes,
        split_apps,
        kill_switch,
    ) {
        if shared.current(attempt) {
            shared.log("WARNING", &format!("profile prepare failed: {e}"));
        }
        return Ok(None);
    }
    shared.set_detail(Detail::Key("detail_applying"));
    shared.check(attempt)?;

    let applied = shared.runtime.block_on(shared.control.config_apply_as(
        Origin::Host,
        ConfigApplyParams {
            source: ApplySource::Whole {
                path: prepared_path.to_string_lossy().into_owned(),
                setup: ApplySetup::default(),
            },
        },
    ));
    match applied {
        Ok(result) => {
            if !result.warnings.is_empty() {
                shared.log(
                    "WARNING",
                    &format!("profile warnings: {} item(s)", result.warnings.len()),
                );
            }
        }
        Err(e) => {
            if shared.current(attempt) {
                shared.log("WARNING", &format!("config apply failed: {e}"));
            }
            return Ok(None);
        }
    }
    shared.check(attempt)?;

    if let Err(e) = shared.runtime.block_on(shared.control.engine_start(Empty {})) {
        if shared.current(attempt) {
            shared.log("WARNING", &format!("engine start failed: {e}"));
        }
        return Ok(None);
    }
    shared.check(attempt)?;

    shared.set_detail(Detail::Key("detail_finding_node"));
    match select_node(shared, attempt)? {
        Some(found) => Ok(Some(found)),
        None => {
            if shared.current(attempt) {
                shared.log("WARNING", "no working node found in this profile");
            }
            Ok(None)
        }
    }
}

#[derive(Clone)]
struct Candidate {
    name: String,
    path: Vec<String>,
}

fn delay_test(shared: &Arc<Shared>, name: &str) -> i32 {
    let result = shared.runtime.block_on(shared.control.delay_test(DelayTestParams {
        proxy: name.to_string(),
        url: Some(TEST_URL.to_string()),
        timeout: Some(4000),
        expected: Some("200-399".to_string()),
    }));
    match result {
        Ok(r) => r.value,
        Err(_) => -1,
    }
}

fn select_node(shared: &Arc<Shared>, attempt: u64) -> Result<Option<String>, FlowError> {
    let groups_response: ProxyGroups = shared
        .runtime
        .block_on(shared.control.proxy_groups(Empty {}))
        .map_err(|e| mark_failed(shared, attempt, format!("proxy.groups failed: {e}")))?;
    shared.check(attempt)?;
    let rules: RuleList = shared
        .runtime
        .block_on(shared.control.rule_list(Empty {}))
        .map_err(|e| mark_failed(shared, attempt, format!("rule.list failed: {e}")))?;
    shared.check(attempt)?;

    let groups: HashMap<&str, &concord_proto::types::GroupInfo> = groups_response
        .groups
        .iter()
        .map(|g| (g.name.as_str(), g))
        .collect();
    let node_names: HashSet<&str> = groups_response
        .nodes
        .iter()
        .map(|n| n.name.as_str())
        .collect();

    let mut target: Option<String> = None;
    for rule in rules.rules.iter().rev() {
        if rule.kind.eq_ignore_ascii_case("match") {
            if groups.contains_key(rule.target.as_str()) {
                target = Some(rule.target.clone());
            }
            break;
        }
    }
    if target.is_none() {
        for group in &groups_response.groups {
            if group.kind == "Selector"
                && group.name != "GLOBAL"
                && !group.hidden
                && group.all.as_ref().is_some_and(|a| !a.is_empty())
            {
                target = Some(group.name.clone());
                break;
            }
        }
    }
    let Some(target) = target else {
        return Ok(None);
    };

    let mut candidates: Vec<Candidate> = Vec::new();
    let mut seen_groups: HashSet<String> = HashSet::new();
    collect_candidates(
        &target,
        &[],
        &groups,
        &node_names,
        &mut candidates,
        &mut seen_groups,
    );
    if candidates.is_empty() {
        return Ok(None);
    }

    let bad = shared.bad_nodes();
    if !bad.is_empty() {
        let filtered: Vec<Candidate> = candidates
            .iter()
            .filter(|c| !bad.contains(&c.name))
            .cloned()
            .collect();
        if !filtered.is_empty() {
            candidates = filtered;
        }
    }

    let last_node = shared.store.lock().unwrap().last_node.clone();
    if !last_node.is_empty() && !bad.contains(&last_node) {
        if let Some(candidate) = candidates.iter().find(|c| c.name == last_node).cloned() {
            let delay = delay_test(shared, &candidate.name);
            shared.check(attempt)?;
            shared.log("INFO", &format!("last node {} delay={delay} ms", candidate.name));
            if delay > 0 && accept_candidate(shared, &candidate, attempt)? {
                return Ok(Some(candidate.name));
            }
            candidates.retain(|c| c.name != candidate.name);
        }
    }

    let total = candidates.len();
    const BATCH: usize = 10;
    for start in (0..total).step_by(BATCH) {
        shared.check(attempt)?;
        let end = (start + BATCH).min(total);
        shared.set_detail(Detail::Test { done: end, total });
        let batch: Vec<Candidate> = candidates[start..end].to_vec();
        let mut handles = Vec::with_capacity(batch.len());
        for candidate in &batch {
            let shared_clone = Arc::clone(shared);
            let name = candidate.name.clone();
            handles.push(shared.runtime.spawn(async move {
                let result = shared_clone
                    .control
                    .delay_test(DelayTestParams {
                        proxy: name.clone(),
                        url: Some(TEST_URL.to_string()),
                        timeout: Some(4000),
                        expected: Some("200-399".to_string()),
                    })
                    .await;
                (name, result.map(|r| r.value).unwrap_or(-1))
            }));
        }
        let results = shared.runtime.block_on(async {
            let mut out = Vec::new();
            for handle in handles {
                if let Ok(value) = handle.await {
                    out.push(value);
                }
            }
            out
        });
        shared.check(attempt)?;
        let mut answered: Vec<(String, i32)> = results
            .into_iter()
            .filter(|(_, delay)| *delay > 0)
            .collect();
        answered.sort_by_key(|(_, delay)| *delay);
        for (name, delay) in answered.into_iter().take(3) {
            shared.check(attempt)?;
            if let Some(candidate) = batch.iter().find(|c| c.name == name).cloned() {
                shared.log("INFO", &format!("delay test chose {} ({delay} ms)", candidate.name));
                if accept_candidate(shared, &candidate, attempt)? {
                    return Ok(Some(candidate.name));
                }
            }
        }
    }
    Ok(None)
}

/// Selects the candidate, then checks its download speed and the sites it must
/// open. A node that only answers pings is marked bad and skipped.
fn accept_candidate(
    shared: &Arc<Shared>,
    candidate: &Candidate,
    attempt: u64,
) -> Result<bool, FlowError> {
    if !select_candidate(shared, candidate, attempt)? {
        return Ok(false);
    }
    let http_port = shared.store.lock().unwrap().http_port;
    shared.set_detail(Detail::Key("detail_speed"));
    let check = verify_node(http_port);
    shared.check(attempt)?;
    if check.usable() {
        shared.log(
            "INFO",
            &format!("node {} is usable: {}", candidate.name, check.summary()),
        );
        return Ok(true);
    }
    shared.log(
        "WARNING",
        &format!(
            "node {} is not usable: {}; skipping it",
            candidate.name,
            check.summary()
        ),
    );
    shared.mark_bad_node(&candidate.name);
    Ok(false)
}

fn collect_candidates(
    group_name: &str,
    path: &[String],
    groups: &HashMap<&str, &concord_proto::types::GroupInfo>,
    node_names: &HashSet<&str>,
    candidates: &mut Vec<Candidate>,
    seen_groups: &mut HashSet<String>,
) {
    if !seen_groups.insert(group_name.to_string()) {
        return;
    }
    let Some(group) = groups.get(group_name) else {
        return;
    };
    let selectable = group.kind == "Selector" || group.fixed.is_some();
    if !selectable {
        return;
    }
    let mut next_path = path.to_vec();
    next_path.push(group_name.to_string());
    let Some(all) = group.all.as_ref() else {
        return;
    };
    for member in all {
        if member.is_empty() || BUILTIN_PROXIES.contains(&member.as_str()) {
            continue;
        }
        if node_names.contains(member.as_str()) {
            candidates.push(Candidate {
                name: member.clone(),
                path: next_path.clone(),
            });
        } else if groups.contains_key(member.as_str()) {
            collect_candidates(
                member.as_str(),
                &next_path,
                groups,
                node_names,
                candidates,
                seen_groups,
            );
        }
    }
}

fn select_candidate(
    shared: &Arc<Shared>,
    candidate: &Candidate,
    attempt: u64,
) -> Result<bool, FlowError> {
    if candidate.path.is_empty() {
        return Ok(false);
    }
    for i in 0..candidate.path.len().saturating_sub(1) {
        let result = shared.runtime.block_on(shared.control.proxy_select(ProxySelectParams {
            group: candidate.path[i].clone(),
            proxy: candidate.path[i + 1].clone(),
        }));
        if let Err(e) = result {
            shared.log(
                "WARNING",
                &format!("select {} -> {} failed: {e}", candidate.path[i], candidate.path[i + 1]),
            );
            return Ok(false);
        }
    }
    let last_group = candidate.path.last().cloned().unwrap_or_default();
    let result = shared.runtime.block_on(shared.control.proxy_select(ProxySelectParams {
        group: last_group.clone(),
        proxy: candidate.name.clone(),
    }));
    match result {
        Ok(_) => {
            shared.check(attempt)?;
            std::thread::sleep(Duration::from_millis(300));
            Ok(true)
        }
        Err(e) => {
            shared.log(
                "WARNING",
                &format!("select {last_group} -> {} failed: {e}", candidate.name),
            );
            Ok(false)
        }
    }
}


