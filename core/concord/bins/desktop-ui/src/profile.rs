//! Clash profile download, preparation for a local-proxy-only Concord core,
//! geodata copy and public IP lookup through the local HTTP proxy.

use std::fs;
use std::io::Read;
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::path::Path;
use std::time::Duration;

use regex::Regex;
use serde_json::{Value, json};

const MAX_PROFILE_BYTES: usize = 6 * 1024 * 1024;
const TEST_GROUP_FALLBACK: &str = "GLOBAL";

const GEOIP: &[u8] = include_bytes!("../../../../../app/src/main/assets/geo/geoip.metadb");
const ASN: &[u8] = include_bytes!("../../../../../app/src/main/assets/geo/ASN.mmdb");
const GEOSITE: &[u8] = include_bytes!("../../../../../app/src/main/assets/geo/geosite.dat");

/// Writes the bundled geodata into the core home so profiles apply offline.
pub fn ensure_geo(home: &Path) -> Result<(), String> {
    let files: [(&str, &[u8]); 3] = [
        ("geoip.metadb", GEOIP),
        ("ASN.mmdb", ASN),
        ("GeoSite.dat", GEOSITE),
    ];
    for (name, data) in files {
        let target = home.join(name);
        let ok = fs::metadata(&target)
            .map(|m| m.len() > 1024)
            .unwrap_or(false);
        if ok {
            continue;
        }
        fs::write(&target, data).map_err(|e| format!("{name}: {e}"))?;
    }
    Ok(())
}

/// Downloads a profile. Rejects web pages and files that are not Clash profiles.
pub fn download_url(client: &reqwest::blocking::Client, url: &str) -> Result<Vec<u8>, String> {
    let url = url.trim();
    if url.is_empty() {
        return Err("empty URL".into());
    }
    let resp = client
        .get(url)
        .header("User-Agent", "YaldaVPN/1.2")
        .header("Accept", "*/*")
        .send()
        .map_err(|e| e.to_string())?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {}", resp.status().as_u16()));
    }
    if let Some(len) = resp.content_length()
        && len as usize > MAX_PROFILE_BYTES
    {
        return Err("profile is too large".into());
    }
    let mut data = Vec::new();
    resp.take((MAX_PROFILE_BYTES + 1) as u64)
        .read_to_end(&mut data)
        .map_err(|e| e.to_string())?;
    if data.len() > MAX_PROFILE_BYTES {
        return Err("profile is too large".into());
    }
    validate_profile_bytes(&data)?;
    Ok(data)
}

/// Reads a profile from a web URL or a local YAML/JSON file.
pub fn load_source(client: &reqwest::blocking::Client, source: &str) -> Result<Vec<u8>, String> {
    let source = source.trim();
    if source.starts_with("http://") || source.starts_with("https://") {
        return download_url(client, source);
    }
    let path = source.strip_prefix("file://").unwrap_or(source);
    let path = Path::new(path);
    let meta = fs::metadata(path).map_err(|e| format!("file: {e}"))?;
    if !meta.is_file() {
        return Err("not a file".into());
    }
    if meta.len() as usize > MAX_PROFILE_BYTES {
        return Err("profile is too large".into());
    }
    let data = fs::read(path).map_err(|e| e.to_string())?;
    validate_profile_bytes(&data)?;
    Ok(data)
}

fn validate_profile_bytes(data: &[u8]) -> Result<(), String> {
    if data.len() < 32 {
        return Err("profile is empty".into());
    }
    if data.len() > MAX_PROFILE_BYTES {
        return Err("profile is too large".into());
    }
    let text = String::from_utf8_lossy(data);
    let lower = text.to_lowercase();
    if lower.contains("<html") || lower.contains("<!doctype html") {
        return Err("the file is a web page".into());
    }
    if !text.contains("proxies") && !text.contains("proxy-providers") {
        return Err("not a Clash profile".into());
    }
    Ok(())
}

/// Whether a profile source is a local file instead of an http(s) URL.
pub fn is_local_source(source: &str) -> bool {
    !source.starts_with("http://") && !source.starts_with("https://")
}

/// Splits a comma or newline separated list of IP ranges and checks each one.
/// Returns the ranges in canonical `address/prefix` form.
pub fn parse_cidr_list(input: &str) -> Result<Vec<String>, ()> {
    let mut out: Vec<String> = Vec::new();
    for part in input.split(|c: char| c == ',' || c == ';' || c.is_whitespace()) {
        let part = part.trim();
        if part.is_empty() {
            continue;
        }
        let (addr_text, prefix_text) = match part.split_once('/') {
            Some((addr, prefix)) => (addr, Some(prefix)),
            None => (part, None),
        };
        let addr: std::net::IpAddr = addr_text.parse().map_err(|_| ())?;
        let max = if addr.is_ipv4() { 32 } else { 128 };
        let prefix = match prefix_text {
            Some(text) => text.parse::<u8>().map_err(|_| ())?,
            None => max,
        };
        if prefix > max {
            return Err(());
        }
        let canonical = format!("{addr}/{prefix}");
        if !out.contains(&canonical) {
            out.push(canonical);
        }
    }
    Ok(out)
}

/// Finds the public IP and country through the local HTTP proxy.
pub fn lookup_ip(http_port: u16) -> (Option<String>, Option<String>) {
    let proxy = match reqwest::Proxy::all(format!("http://127.0.0.1:{http_port}")) {
        Ok(proxy) => proxy,
        Err(_) => return (None, None),
    };
    let client = match reqwest::blocking::Client::builder()
        .proxy(proxy)
        .timeout(Duration::from_secs(6))
        .user_agent("YaldaVPN/1.2")
        .build()
    {
        Ok(client) => client,
        Err(_) => return (None, None),
    };
    let endpoints = [
        "https://ipwho.is/?fields=success,ip,country,country_code",
        "https://ipapi.co/json/",
    ];
    for endpoint in endpoints {
        let Ok(resp) = client.get(endpoint).header("Accept", "application/json").send() else {
            continue;
        };
        if !resp.status().is_success() {
            continue;
        }
        let mut body = String::new();
        if resp.take(8192).read_to_string(&mut body).is_err() {
            continue;
        }
        let Ok(value) = serde_json::from_str::<Value>(body.trim()) else {
            continue;
        };
        let ip = value.get("ip").and_then(Value::as_str).unwrap_or("").trim().to_string();
        if ip.is_empty() || ip.len() > 64 {
            continue;
        }
        let country = value
            .get("country")
            .and_then(Value::as_str)
            .or_else(|| value.get("country_name").and_then(Value::as_str))
            .unwrap_or("")
            .trim()
            .to_string();
        return (Some(ip), if country.is_empty() { None } else { Some(country) });
    }
    (None, None)
}

/// IPv4 address of this computer on the local network, when it has one.
pub fn lan_ip() -> Option<String> {
    let socket = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).ok()?;
    socket.connect((Ipv4Addr::new(8, 8, 8, 8), 80)).ok()?;
    match socket.local_addr().ok()? {
        SocketAddr::V4(addr) if !addr.ip().is_loopback() && !addr.ip().is_unspecified() => {
            Some(addr.ip().to_string())
        }
        SocketAddr::V6(addr) => {
            let v6 = addr.ip();
            if !v6.is_loopback() && !v6.is_unspecified() {
                Some(v6.to_string())
            } else {
                None
            }
        }
        _ => None,
    }
}

/// Writes the prepared profile: local listeners, DNS through the proxy, and a
/// core-owned TUN that routes all traffic when VPN mode is on.
pub fn prepare_profile(
    raw_path: &Path,
    out_path: &Path,
    http_port: u16,
    socks_port: u16,
    share_lan: bool,
    vpn_mode: bool,
    split_routes: &[String],
    split_apps: &[String],
    kill_switch: bool,
) -> Result<(), String> {
    let bytes = fs::read(raw_path).map_err(|e| format!("reading profile: {e}"))?;
    let text = String::from_utf8_lossy(&bytes).to_string();
    let group = find_dns_group(&text);
    let trimmed = text.trim();
    let output = if trimmed.starts_with('{') {
        prepare_json(
            trimmed,
            &group,
            http_port,
            socks_port,
            share_lan,
            vpn_mode,
            split_routes,
            split_apps,
            kill_switch,
        )?
    } else {
        prepare_yaml(
            &text,
            &group,
            http_port,
            socks_port,
            share_lan,
            vpn_mode,
            split_routes,
            split_apps,
            kill_switch,
        )
    };
    fs::write(out_path, output).map_err(|e| format!("writing prepared profile: {e}"))?;
    Ok(())
}

fn prepare_json(
    text: &str,
    group: &str,
    http_port: u16,
    socks_port: u16,
    share_lan: bool,
    vpn_mode: bool,
    split_routes: &[String],
    split_apps: &[String],
    kill_switch: bool,
) -> Result<String, String> {
    let mut root: Value = serde_json::from_str(text).map_err(|e| format!("JSON profile: {e}"))?;
    let Some(obj) = root.as_object_mut() else {
        return Err("JSON profile is not an object".into());
    };
    for key in [
        "tun",
        "listeners",
        "tunnels",
        "ss-config",
        "vmess-config",
        "tuic-server",
        "redir-port",
        "tproxy-port",
        "iptables",
        "auto-redirect",
        "external-controller",
        "external-controller-tls",
        "external-controller-unix",
        "external-controller-pipe",
        "secret",
        "dns",
    ] {
        obj.remove(key);
    }
    obj.insert(
        "dns".into(),
        json!({
            "enable": true,
            "ipv6": false,
            "enhanced-mode": "fake-ip",
            "fake-ip-range": "198.18.0.1/16",
            "default-nameserver": ["8.8.8.8", "1.1.1.1"],
            "proxy-server-nameserver": ["8.8.8.8", "1.1.1.1"],
            "nameserver": [
                format!("https://1.1.1.1/dns-query#{group}"),
                format!("https://8.8.8.8/dns-query#{group}")
            ]
        }),
    );
    if vpn_mode {
        obj.insert("tun".into(), tun_json(split_routes, kill_switch));
    }
    obj.insert("port".into(), json!(http_port));
    obj.insert("socks-port".into(), json!(socks_port));
    obj.insert("mixed-port".into(), json!(0));
    obj.insert("allow-lan".into(), json!(share_lan));
    obj.insert("bind-address".into(), json!("*"));
    obj.insert("log-level".into(), json!("warning"));
    if vpn_mode && !split_apps.is_empty() {
        // Excluded apps go direct: the core matches the owner process of each
        // connection and skips the proxy node for it.
        let rules = obj.entry("rules".to_string()).or_insert_with(|| json!([]));
        if let Some(list) = rules.as_array_mut() {
            let mut added: Vec<Value> = split_apps
                .iter()
                .map(|name| json!(format!("PROCESS-NAME,{name},DIRECT")))
                .collect();
            added.append(list);
            *list = added;
        }
    }
    Ok(root.to_string())
}

fn prepare_yaml(
    text: &str,
    group: &str,
    http_port: u16,
    socks_port: u16,
    share_lan: bool,
    vpn_mode: bool,
    split_routes: &[String],
    split_apps: &[String],
    kill_switch: bool,
) -> String {
    let mut cleaned = text.to_string();
    for key in [
        "dns",
        "port",
        "socks-port",
        "mixed-port",
        "allow-lan",
        "bind-address",
        "tun",
        "listeners",
        "tunnels",
        "ss-config",
        "vmess-config",
        "tuic-server",
        "redir-port",
        "tproxy-port",
        "iptables",
        "auto-redirect",
        "external-controller",
        "external-controller-tls",
        "external-controller-unix",
        "external-controller-pipe",
        "secret",
        "log-level",
    ] {
        cleaned = strip_top_level_section(&cleaned, key);
    }
    let dns_1 = serde_json::to_string(&format!("https://1.1.1.1/dns-query#{group}"))
        .unwrap_or_else(|_| "\"https://1.1.1.1/dns-query#GLOBAL\"".into());
    let dns_2 = serde_json::to_string(&format!("https://8.8.8.8/dns-query#{group}"))
        .unwrap_or_else(|_| "\"https://8.8.8.8/dns-query#GLOBAL\"".into());
    if vpn_mode && !split_apps.is_empty() {
        // Excluded apps go direct before any other rule can send them to a proxy.
        cleaned = prepend_yaml_rules(&cleaned, split_apps);
    }
    let mut out = String::new();
    out.push_str(cleaned.trim_end());
    out.push_str("\n\ndns:\n");
    out.push_str("  enable: true\n");
    out.push_str("  ipv6: false\n");
    out.push_str("  enhanced-mode: fake-ip\n");
    out.push_str("  fake-ip-range: 198.18.0.1/16\n");
    out.push_str("  default-nameserver:\n    - 8.8.8.8\n    - 1.1.1.1\n");
    out.push_str("  proxy-server-nameserver:\n    - 8.8.8.8\n    - 1.1.1.1\n");
    out.push_str("  nameserver:\n");
    out.push_str(&format!("    - {dns_1}\n"));
    out.push_str(&format!("    - {dns_2}\n"));
    out.push_str(&format!("port: {http_port}\n"));
    out.push_str(&format!("socks-port: {socks_port}\n"));
    out.push_str("mixed-port: 0\n");
    out.push_str(&format!("allow-lan: {}\n", if share_lan { "true" } else { "false" }));
    out.push_str("bind-address: \"*\"\n");
    out.push_str("log-level: warning\n");
    if vpn_mode {
        out.push_str("tun:\n");
        out.push_str("  enable: true\n");
        out.push_str("  auto-route: true\n");
        out.push_str("  auto-detect-interface: true\n");
        out.push_str("  dns-hijack:\n");
        out.push_str("    - any:53\n");
        if kill_switch {
            out.push_str("  strict-route: true\n");
        }
        if !split_routes.is_empty() {
            out.push_str("  route-exclude-address:\n");
            for range in split_routes {
                let quoted = serde_json::to_string(range).unwrap_or_else(|_| "\"\"".into());
                out.push_str(&format!("    - {quoted}\n"));
            }
        }
    }
    out
}

/// Adds `PROCESS-NAME,<app>,DIRECT` rules at the top of the top-level `rules:` list.
fn prepend_yaml_rules(text: &str, apps: &[String]) -> String {
    let lines: Vec<&str> = text.split('\n').collect();
    let mut rules_line: Option<usize> = None;
    for (index, line) in lines.iter().enumerate() {
        let no_cr = line.strip_suffix('\r').unwrap_or(line);
        if no_cr.trim() == "rules:" && !no_cr.starts_with(char::is_whitespace) {
            rules_line = Some(index);
            break;
        }
    }
    let Some(index) = rules_line else {
        return text.to_string();
    };
    let mut indent = "  ".to_string();
    for line in lines.iter().skip(index + 1) {
        let no_cr = line.strip_suffix('\r').unwrap_or(line);
        let trimmed = no_cr.trim_start();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if trimmed.starts_with('-') {
            let spaces = no_cr.len() - trimmed.len();
            indent = " ".repeat(spaces);
        }
        break;
    }
    let mut out = String::with_capacity(text.len() + apps.len() * 40);
    for (i, line) in lines.iter().enumerate() {
        let no_cr = line.strip_suffix('\r').unwrap_or(line);
        out.push_str(line);
        out.push('\n');
        if i == index {
            for app in apps {
                out.push_str(&format!("{indent}- PROCESS-NAME,{app},DIRECT\n"));
            }
            let _ = no_cr;
        }
    }
    // The loop adds a newline after every line; remove the extra trailing one.
    if out.ends_with('\n') && text.ends_with('\n') {
        out.pop();
    }
    out
}

/// The TUN the core opens itself on a desktop: it takes every route and every DNS
/// query, and the core keeps its own outbound sockets off the device.
fn tun_json(split_routes: &[String], kill_switch: bool) -> Value {
    let mut tun = json!({
        "enable": true,
        "auto-route": true,
        "auto-detect-interface": true,
        "dns-hijack": ["any:53"]
    });
    if let Some(obj) = tun.as_object_mut() {
        if kill_switch {
            obj.insert("strict-route".into(), json!(true));
        }
        if !split_routes.is_empty() {
            obj.insert("route-exclude-address".into(), json!(split_routes));
        }
    }
    tun
}

pub fn find_dns_group(text: &str) -> String {
    let pattern = Regex::new(r#"(?im)^\s*(?:-\s*)?[\"']?MATCH\s*,\s*([^\r\n\"']+)"#)
        .expect("valid regex");
    let mut last: Option<String> = None;
    for caps in pattern.captures_iter(text) {
        if let Some(m) = caps.get(1) {
            let mut group = m.as_str().trim();
            if let Some((before, _)) = group.split_once(" #") {
                group = before.trim();
            }
            group = group.trim_matches(|c: char| {
                c.is_whitespace() || matches!(c, ',' | ']' | '}' | '"' | '\'')
            });
            if !group.is_empty() {
                last = Some(group.to_string());
            }
        }
    }
    if let Some(group) = last
        && !group.is_empty()
        && !matches!(
            group.to_ascii_uppercase().as_str(),
            "DIRECT" | "REJECT" | "REJECT-DROP" | "PASS"
        )
    {
        return group;
    }
    TEST_GROUP_FALLBACK.to_string()
}

fn strip_top_level_section(text: &str, key: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut skipping = false;
    for line in text.split('\n') {
        let no_cr = line.strip_suffix('\r').unwrap_or(line);
        let top_level = !no_cr.is_empty()
            && !no_cr.chars().next().is_some_and(char::is_whitespace)
            && !no_cr.starts_with('#');
        if skipping {
            if top_level {
                skipping = false;
            } else {
                continue;
            }
        }
        if top_level {
            if let Some((name, _)) = no_cr.split_once(':')
                && name.trim() == key
            {
                skipping = true;
                continue;
            }
        }
        out.push_str(line);
        out.push('\n');
    }
    out
}
