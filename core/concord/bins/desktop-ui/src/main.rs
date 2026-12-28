//! Yalda desktop: one native window running the embedded Concord core as a
//! local SOCKS5/HTTP proxy, or as a TUN VPN when VPN mode is on.

#![cfg_attr(target_os = "windows", windows_subsystem = "windows")]

mod backend;
mod i18n;
mod killswitch;
mod profile;
mod ui;

use std::sync::Arc;

fn main() -> eframe::Result {
    let backend = match backend::Backend::new() {
        Ok(backend) => backend,
        Err(message) => {
            eprintln!("Yalda desktop could not start: {message}");
            std::process::exit(1);
        }
    };
    let ui_backend = Arc::clone(&backend);

    // Use the wgpu backend on Windows (D3D12, can run on the software rasterizer)
    // so the app works on machines without an OpenGL driver (e.g. Windows Server).
    // Keep glow on other platforms.
    let renderer = {
        #[cfg(target_os = "windows")]
        {
            eframe::Renderer::Wgpu
        }
        #[cfg(not(target_os = "windows"))]
        {
            eframe::Renderer::Glow
        }
    };

    #[cfg(target_os = "windows")]
    let mut wgpu_options = eframe::egui_wgpu::WgpuConfiguration::default();
    #[cfg(target_os = "windows")]
    {
        use std::sync::Arc;
        let selector: eframe::egui_wgpu::NativeAdapterSelectorMethod = Arc::new(
            |adapters, _surface| {
                // Prefer a real GPU when one is present; otherwise fall back to a
                // software (CPU) adapter so headless servers without a GPU still run.
                adapters
                    .iter()
                    .find(|a| {
                        a.get_info().device_type != eframe::wgpu::DeviceType::Cpu
                    })
                    .or_else(|| {
                        adapters
                            .iter()
                            .find(|a| a.get_info().device_type == eframe::wgpu::DeviceType::Cpu)
                    })
                    .cloned()
                    .ok_or_else(|| "no suitable wgpu adapter found".to_string())
            },
        );
        if let eframe::egui_wgpu::WgpuSetup::CreateNew(create_new) =
            &mut wgpu_options.wgpu_setup
        {
            create_new.native_adapter_selector = Some(selector);
        }
    }

    // Load the application icon from the Android launcher icon so the window /
    // taskbar icon matches the Android app icon.
    let app_icon = (|| {
        let bytes = include_bytes!("../../../../../app/src/main/res/mipmap-xxxhdpi/ic_launcher.png");
        let img = image::load_from_memory(bytes).ok()?;
        let rgba = img.to_rgba8();
        let width = rgba.width();
        let height = rgba.height();
        Some(eframe::egui::IconData {
            rgba: rgba.into_raw(),
            width,
            height,
        })
    })();

    let mut viewport = eframe::egui::ViewportBuilder::default()
        .with_title("Yalda VPN")
        .with_inner_size([376.65, 560.0])
        .with_min_inner_size([220.0, 300.0])
        .with_clamp_size_to_monitor_size(true);
    if let Some(icon) = app_icon {
        viewport = viewport.with_icon(std::sync::Arc::new(icon));
    }

    let options = eframe::NativeOptions {
        viewport,
        centered: true,
        renderer,
        #[cfg(target_os = "windows")]
        wgpu_options,
        ..Default::default()
    };
    let result = eframe::run_native(
        "Yalda VPN",
        options,
        Box::new(move |cc| Ok(Box::new(ui::YaldaApp::new(cc, ui_backend)))),
    );
    drop(backend);
    result
}
