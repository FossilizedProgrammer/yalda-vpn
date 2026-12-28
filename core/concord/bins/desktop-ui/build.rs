//! Embed the application icon into the Windows executable.

fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }

    let manifest_dir = std::env::var("CARGO_MANIFEST_DIR").expect("CARGO_MANIFEST_DIR");
    let ico_path = format!("{}/icon.ico", manifest_dir);
    println!("cargo:rerun-if-changed={}", ico_path);

    let out_dir = std::env::var("OUT_DIR").expect("OUT_DIR");
    let rc_path = format!("{}/icon.rc", out_dir);
    let res_path = format!("{}/icon.o", out_dir);

    let ico_path_rc = ico_path.replace('\\', "\\\\");
    std::fs::write(&rc_path, format!("1 ICON \"{}\"\n", ico_path_rc))
        .expect("write icon.rc");

    // Prefer the cross toolchain name; fall back to a plain windres on PATH.
    let windres = if std::process::Command::new("x86_64-w64-mingw32-windres")
        .arg("--version")
        .output()
        .map(|o| o.status.success())
        .unwrap_or(false)
    {
        "x86_64-w64-mingw32-windres"
    } else {
        "windres"
    };

    let status = std::process::Command::new(windres)
        .args(["-i", &rc_path, "-O", "coff", "-o", &res_path])
        .status()
        .unwrap_or_else(|e| panic!("failed to run {windres}: {e}"));
    assert!(status.success(), "{windres} failed");

    println!("cargo:rustc-link-arg={}", res_path);
}