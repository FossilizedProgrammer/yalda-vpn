//! Kill switch for VPN mode. On Linux, policy routing keeps the core's own
//! connections (uid 0) and split-tunnel ranges on the main table, while every
//! other connection falls to a table with a blackhole default route once the
//! TUN device and its routes are gone.

#[cfg(target_os = "linux")]
const TABLE: &str = "51820";
#[cfg(target_os = "linux")]
const UID_PRIORITY: &str = "31820";
#[cfg(target_os = "linux")]
const SPLIT_PRIORITY: &str = "31821";
#[cfg(target_os = "linux")]
const BLOCK_PRIORITY: &str = "31822";

/// Installs the kill switch rules. `routes` are the split-tunnel ranges that
/// must stay reachable through the main routing table.
#[cfg(target_os = "linux")]
pub fn apply(routes: &[String]) -> Result<(), String> {
    clear();
    let mut errors: Vec<String> = Vec::new();
    for family in ["-4", "-6"] {
        let v4 = family == "-4";
        if let Err(e) = ip(&[family, "route", "replace", "blackhole", "default", "table", TABLE])
            && v4
        {
            errors.push(e);
        }
        if let Err(e) = ip(&[
            family,
            "rule",
            "add",
            "priority",
            UID_PRIORITY,
            "uidrange",
            "0-0",
            "lookup",
            "main",
        ]) && v4
        {
            errors.push(e);
        }
        for route in routes {
            if route.contains(':') == v4 {
                continue;
            }
            if let Err(e) = ip(&[
                family,
                "rule",
                "add",
                "priority",
                SPLIT_PRIORITY,
                "to",
                route,
                "lookup",
                "main",
            ]) && v4
            {
                errors.push(e);
            }
        }
        if let Err(e) = ip(&[family, "rule", "add", "priority", BLOCK_PRIORITY, "lookup", TABLE])
            && v4
        {
            errors.push(e);
        }
    }
    if errors.is_empty() {
        Ok(())
    } else {
        Err(errors.join("; "))
    }
}

#[cfg(target_os = "linux")]
pub fn clear() {
    for family in ["-4", "-6"] {
        for priority in [BLOCK_PRIORITY, SPLIT_PRIORITY, UID_PRIORITY] {
            for _ in 0..64 {
                if ip(&[family, "rule", "del", "priority", priority]).is_err() {
                    break;
                }
            }
        }
        let _ = ip(&[family, "route", "flush", "table", TABLE]);
    }
}

#[cfg(target_os = "linux")]
fn ip(args: &[&str]) -> Result<(), String> {
    let output = std::process::Command::new("ip")
        .args(args)
        .output()
        .map_err(|e| format!("ip {}: {e}", args.join(" ")))?;
    if output.status.success() {
        return Ok(());
    }
    let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
    let reason = if stderr.is_empty() {
        format!("exit {}", output.status)
    } else {
        stderr
    };
    Err(format!("ip {}: {reason}", args.join(" ")))
}

#[cfg(not(target_os = "linux"))]
pub fn apply(_routes: &[String]) -> Result<(), String> {
    Err("kill switch is only available on Linux".into())
}

#[cfg(not(target_os = "linux"))]
pub fn clear() {}
