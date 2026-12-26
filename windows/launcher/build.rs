use std::{env, process::Command};

/// The icon, the version and the manifest become part of Sonora.exe.
fn main() {
    println!("cargo:rerun-if-changed=sonora.rc");
    println!("cargo:rerun-if-changed=sonora.manifest");
    println!("cargo:rerun-if-changed=sonora.ico");
    println!("cargo:rerun-if-env-changed=SONORA_VERSION");
    let version = env::var("SONORA_VERSION").unwrap_or("0.0.0".into());
    let out = format!("{}/sonora.res.o", env::var("OUT_DIR").unwrap());
    let done = Command::new("x86_64-w64-mingw32-windres")
        .arg(format!("-DVERSION=\\\"{version}\\\""))
        .arg(format!("-DNUMBERS={},0", version.replace('.', ",")))
        .args(["sonora.rc", &out])
        .status();
    assert!(done.is_ok_and(|s| s.success()), "windres failed");
    println!("cargo:rustc-link-arg-bin=Sonora={out}");
}
