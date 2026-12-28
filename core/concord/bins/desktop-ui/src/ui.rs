//! Native egui window: warm Yalda theme, status card, flap-style connect board,
//! local proxy addresses, settings and logs.

use std::sync::Arc;
use std::io::Cursor;
use std::process::Command;
use std::sync::mpsc;

use rodio::Source;
use std::time::{Duration, Instant};

use eframe::egui::{
    self, Align, Align2, Color32, CornerRadius, Layout, Margin, RichText, Stroke, TextureHandle,
    TextureOptions,
};

use crate::backend::{self, Backend, ConnState, Snapshot};
use crate::i18n::{self, LANGS};

const TEXT: Color32 = Color32::from_rgb(51, 32, 30);
const MUTED: Color32 = Color32::from_rgb(122, 95, 88);
const ACCENT: Color32 = Color32::from_rgb(166, 58, 70);
const SUCCESS: Color32 = Color32::from_rgb(47, 125, 76);
const DANGER: Color32 = Color32::from_rgb(178, 58, 72);
const WARNING: Color32 = Color32::from_rgb(176, 122, 30);
const CARD: Color32 = Color32::from_rgba_premultiplied(255, 251, 244, 238);
const MODAL_FILL: Color32 = Color32::from_rgb(255, 248, 238);
const CARD_LINE: Color32 = Color32::from_rgba_premultiplied(166, 58, 70, 52);
const SECONDARY_FILL: Color32 = Color32::from_rgb(249, 239, 228);
const SECONDARY_LINE: Color32 = Color32::from_rgba_premultiplied(166, 58, 70, 90);
const FLAP_GLYPH: Color32 = Color32::from_rgb(236, 229, 210);
const FLAP_LINE: Color32 = Color32::from_rgb(106, 88, 64);

const BG_IMAGE: &[u8] = include_bytes!("../../../../../app/src/main/res/drawable-nodpi/bg_space.jpg");
const LOGO_IMAGE: &[u8] = include_bytes!("../../../../../app/src/main/res/drawable-nodpi/logo_mark.png");
const SETTINGS_ICON: &[u8] = include_bytes!("../assets/ic_settings.png");
const DONATE_ICON: &[u8] = include_bytes!("../../../../../app/src/main/res/drawable-nodpi/donate_diamond.png");
const DONATE_QR: &[u8] = include_bytes!("../../../../../app/src/main/res/drawable-nodpi/donate_monero_qr.png");
const SOUND_FLAP_1: &[u8] = include_bytes!("../../../../../app/src/main/res/raw/flap_flap_1.wav");
const SOUND_FLAP_2: &[u8] = include_bytes!("../../../../../app/src/main/res/raw/flap_flap_2.wav");
const SOUND_FLAP_3: &[u8] = include_bytes!("../../../../../app/src/main/res/raw/flap_flap_3.wav");
const SOUND_FLAP_4: &[u8] = include_bytes!("../../../../../app/src/main/res/raw/flap_flap_4.wav");
const SOUND_TAP_1: &[u8] = include_bytes!("../../../../../app/src/main/res/raw/flap_tap_1.wav");
const SOUND_TAP_2: &[u8] = include_bytes!("../../../../../app/src/main/res/raw/flap_tap_2.wav");
const SOUND_LATCH: &[u8] = include_bytes!("../../../../../app/src/main/res/raw/flap_latch_1.wav");

const DRUM: &str = " ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
const STAGGER_MS: u64 = 60;
const STEP_MS: u64 = 85;
const PHASE_GAP_MS: u64 = 130;
const MAX_STEPS: usize = 6;
const FLAP_COLUMNS: usize = 10;

#[derive(Clone, Copy)]
enum SoundEvent {
    Flap,
    Latch,
}

#[derive(Clone)]
struct FlapState {
    target: String,
    shown: Vec<char>,
    start_chars: Vec<char>,
    end_chars: Vec<char>,
    paths: Vec<Vec<char>>,
    scale: Vec<f32>,
    anim_start: Option<Instant>,
    anim_duration_ms: u64,
    next_phase_at: Option<Instant>,
    pending_fill: bool,
    fill_word: String,
    latch_at_end: bool,
    sound: Option<SoundEvent>,
}

impl FlapState {
    fn new(initial: &str) -> Self {
        let word = initial.to_uppercase();
        let chars: Vec<char> = word.chars().collect();
        Self {
            target: word,
            shown: chars.clone(),
            start_chars: chars.clone(),
            end_chars: chars.clone(),
            paths: vec![Vec::new(); chars.len()],
            scale: vec![1.0; chars.len()],
            anim_start: None,
            anim_duration_ms: 0,
            next_phase_at: None,
            pending_fill: false,
            fill_word: String::new(),
            latch_at_end: false,
            sound: None,
        }
    }

    fn flap_path(from: char, to: char, backwards: bool) -> Vec<char> {
        let drum: Vec<char> = DRUM.chars().collect();
        let n = drum.len();
        let start = drum.iter().position(|&c| c == from).unwrap_or(0);
        let end = drum.iter().position(|&c| c == to).unwrap_or(0);
        let steps = if backwards {
            (start + n - end) % n
        } else {
            (end + n - start) % n
        };
        if steps == 0 {
            return Vec::new();
        }
        let first = ((steps as isize) - (MAX_STEPS as isize) + 1).max(1) as usize;
        let mut out = Vec::with_capacity(steps - first + 1);
        for k in first..=steps {
            let index = if backwards {
                ((start as isize) - (k as isize)).rem_euclid(n as isize) as usize
            } else {
                (start + k) % n
            };
            out.push(drum[index]);
        }
        out
    }

    fn begin_phase(&mut self, from: &[char], to: &[char], backwards: bool, latch: bool) {
        self.start_chars = from.to_vec();
        self.end_chars = to.to_vec();
        self.latch_at_end = latch;
        let count = to.len();
        self.shown = vec![' '; count];
        self.scale = vec![1.0; count];
        self.paths = Vec::with_capacity(count);
        let mut longest = 0usize;
        for i in 0..count {
            let a = if i < from.len() { from[i] } else { ' ' };
            let b = to[i];
            let path = Self::flap_path(a, b, backwards);
            if path.len() > longest {
                longest = path.len();
            }
            self.paths.push(path);
        }
        for i in 0..count {
            let a = if i < from.len() { from[i] } else { ' ' };
            self.shown[i] = a;
        }
        if longest == 0 {
            for i in 0..count {
                self.shown[i] = to[i];
            }
            if self.latch_at_end {
                self.sound = Some(SoundEvent::Latch);
            }
            self.anim_start = None;
            self.anim_duration_ms = 0;
            self.next_phase_at = Some(Instant::now() + Duration::from_millis(PHASE_GAP_MS));
            return;
        }
        let dur = STAGGER_MS * (count.saturating_sub(1) as u64)
            + STEP_MS * (longest as u64)
            + STEP_MS;
        self.anim_duration_ms = dur;
        self.anim_start = Some(Instant::now());
        self.apply_frame(0);
    }

    fn apply_frame(&mut self, time_ms: u64) {
        let mut stepped = false;
        for i in 0..self.shown.len() {
            let local = time_ms as i64 - (STAGGER_MS as i64 * i as i64);
            let path = &self.paths[i];
            let first = if i < self.start_chars.len() {
                self.start_chars[i]
            } else {
                ' '
            };
            if local < 0 {
                self.shown[i] = first;
                self.scale[i] = 1.0;
            } else if (local as u64) >= (path.len() as u64) * STEP_MS {
                self.shown[i] = self.end_chars[i];
                self.scale[i] = 1.0;
            } else {
                let step = (local as u64 / STEP_MS) as usize;
                let frac = (local as u64 % STEP_MS) as f32 / STEP_MS as f32;
                let before = if step == 0 { first } else { path[step - 1] };
                let glyph = if frac < 0.5 { before } else { path[step] };
                if glyph != self.shown[i] {
                    stepped = true;
                }
                self.shown[i] = glyph;
                self.scale[i] = (std::f32::consts::PI * frac).cos().abs().max(0.06);
            }
        }
        if stepped {
            self.sound = Some(SoundEvent::Flap);
        }
    }

    fn set_label(&mut self, label: &str) {
        let label = label.to_uppercase();
        if label == self.target {
            return;
        }
        self.target = label.clone();
        self.anim_start = None;
        self.next_phase_at = None;
        let from = self.shown.clone();
        let blank = vec![' '; from.len()];
        self.pending_fill = true;
        self.fill_word = label;
        self.begin_phase(&from, &blank, true, false);
    }

    fn tick(&mut self, now: Instant) {
        if let Some(start) = self.anim_start {
            let elapsed = now.duration_since(start).as_millis() as u64;
            if elapsed >= self.anim_duration_ms {
                let n = self.end_chars.len();
                self.shown = self.end_chars.clone();
                self.scale = vec![1.0; n];
                if self.latch_at_end {
                    self.sound = Some(SoundEvent::Latch);
                }
                self.anim_start = None;
                if self.pending_fill {
                    self.next_phase_at = Some(now + Duration::from_millis(PHASE_GAP_MS));
                }
            } else {
                self.apply_frame(elapsed);
            }
        }
        if let Some(t) = self.next_phase_at {
            if now >= t {
                self.next_phase_at = None;
                if self.pending_fill {
                    self.pending_fill = false;
                    let word: Vec<char> = self.fill_word.chars().collect();
                    let empty = vec![' '; word.len()];
                    self.begin_phase(&empty, &word, false, true);
                }
            }
        }
    }

    fn is_animating(&self) -> bool {
        self.anim_start.is_some() || self.next_phase_at.is_some()
    }
}

struct SoundManager {
    _stream: rodio::OutputStream,
    handle: rodio::OutputStreamHandle,
    flap: Vec<&'static [u8]>,
    tap: Vec<&'static [u8]>,
    latch: &'static [u8],
    last_sound_at: Instant,
    muted: bool,
}

impl SoundManager {
    fn new() -> Option<Self> {
        let (stream, handle) = rodio::OutputStream::try_default().ok()?;
        Some(Self {
            _stream: stream,
            handle,
            flap: vec![SOUND_FLAP_1, SOUND_FLAP_2, SOUND_FLAP_3, SOUND_FLAP_4],
            tap: vec![SOUND_TAP_1, SOUND_TAP_2],
            latch: SOUND_LATCH,
            last_sound_at: Instant::now() - Duration::from_secs(1),
            muted: false,
        })
    }

    fn play_flap(&mut self) {
        if self.muted {
            return;
        }
        let now = Instant::now();
        if now.duration_since(self.last_sound_at) < Duration::from_millis(28) {
            return;
        }
        self.last_sound_at = now;
        let r: u32 = rand::random();
        let idx = (r as usize) % self.flap.len();
        let bytes = self.flap[idx];
        self.play_bytes(bytes, 0.45);
        let r2: u8 = rand::random();
        if r2 % 4 == 0 {
            let r3: u32 = rand::random();
            let tidx = (r3 as usize) % self.tap.len();
            self.play_bytes(self.tap[tidx], 0.22);
        }
    }

    fn play_latch(&mut self) {
        if self.muted {
            return;
        }
        self.play_bytes(self.latch, 0.5);
    }

    fn play_bytes(&self, bytes: &'static [u8], volume: f32) {
        let cursor = Cursor::new(bytes);
        let Ok(decoder) = rodio::Decoder::new(cursor) else {
            return;
        };
        let source = decoder.convert_samples::<f32>();
        let source = source.amplify(volume);
        let _ = self.handle.play_raw(source);
    }
}

pub struct YaldaApp {
    backend: Arc<Backend>,
    bg: TextureHandle,
    logo: TextureHandle,
    settings_icon: TextureHandle,
    donate_icon: TextureHandle,
    donate_qr: TextureHandle,
    settings_open: bool,
    donate_open: bool,
    logs_open: bool,
    socks_edit: String,
    http_edit: String,
    url_input: String,
    url_paste_at: Option<Instant>,
    url_focus_pending: bool,
    split_edit: String,
    split_app_edit: String,
    file_pick_rx: Option<mpsc::Receiver<Result<Option<String>, ()>>>,
    app_pick_rx: Option<mpsc::Receiver<Result<Option<String>, ()>>>,
    zoom: f32,
    toast: Option<(String, Instant)>,
    flap: FlapState,
    sound: Option<SoundManager>,
}

impl YaldaApp {
    pub fn new(cc: &eframe::CreationContext<'_>, backend: Arc<Backend>) -> Self {
        configure_fonts(&cc.egui_ctx);
        cc.egui_ctx.set_visuals(egui::Visuals::light());

        let bg_image = image::load_from_memory(BG_IMAGE).expect("background image");
        let bg_size = [bg_image.width() as usize, bg_image.height() as usize];
        let bg_rgba = bg_image.to_rgba8();
        let bg_color = egui::ColorImage::from_rgba_unmultiplied(bg_size, bg_rgba.as_raw());
        let bg = cc
            .egui_ctx
            .load_texture("bg", bg_color, TextureOptions::LINEAR);

        let logo_image = image::load_from_memory(LOGO_IMAGE).expect("logo image");
        let logo_size = [logo_image.width() as usize, logo_image.height() as usize];
        let logo_rgba = logo_image.to_rgba8();
        let logo_color = egui::ColorImage::from_rgba_unmultiplied(logo_size, logo_rgba.as_raw());
        let logo = cc
            .egui_ctx
            .load_texture("logo", logo_color, TextureOptions::LINEAR);

        let settings_icon_image = image::load_from_memory(SETTINGS_ICON).expect("settings icon");
        let settings_icon_size = [settings_icon_image.width() as usize, settings_icon_image.height() as usize];
        let settings_icon_rgba = settings_icon_image.to_rgba8();
        let settings_icon_color = egui::ColorImage::from_rgba_unmultiplied(settings_icon_size, settings_icon_rgba.as_raw());
        let settings_icon = cc
            .egui_ctx
            .load_texture("settings_icon", settings_icon_color, TextureOptions::LINEAR);

        let donate_icon_image = image::load_from_memory(DONATE_ICON).expect("donate icon");
        let donate_icon_size = [donate_icon_image.width() as usize, donate_icon_image.height() as usize];
        let donate_icon_rgba = donate_icon_image.to_rgba8();
        let donate_icon_color = egui::ColorImage::from_rgba_unmultiplied(donate_icon_size, donate_icon_rgba.as_raw());
        let donate_icon = cc
            .egui_ctx
            .load_texture("donate_icon", donate_icon_color, TextureOptions::LINEAR);

        let donate_qr_image = image::load_from_memory(DONATE_QR).expect("donate qr");
        let donate_qr_size = [donate_qr_image.width() as usize, donate_qr_image.height() as usize];
        let donate_qr_rgba = donate_qr_image.to_rgba8();
        let donate_qr_color = egui::ColorImage::from_rgba_unmultiplied(donate_qr_size, donate_qr_rgba.as_raw());
        let donate_qr = cc
            .egui_ctx
            .load_texture("donate_qr", donate_qr_color, TextureOptions::LINEAR);

        let snap = backend.snapshot();
        YaldaApp {
            backend,
            bg,
            logo,
            settings_open: false,
            donate_open: false,
            logs_open: false,
            socks_edit: snap.socks_port.to_string(),
            http_edit: snap.http_port.to_string(),
            url_input: String::new(),
            url_paste_at: None,
            url_focus_pending: false,
            split_edit: snap.split_routes.join(", "),
            split_app_edit: String::new(),
            file_pick_rx: None,
            app_pick_rx: None,
            zoom: 1.0,
            toast: None,
            flap: FlapState::new("CONNECT"),
            sound: SoundManager::new(),
            settings_icon,
            donate_icon,
            donate_qr,
        }
    }

    fn toast(&mut self, text: String) {
        self.toast = Some((text, Instant::now()));
    }

    fn open_settings(&mut self, snap: &Snapshot) {
        self.settings_open = true;
        self.socks_edit = snap.socks_port.to_string();
        self.http_edit = snap.http_port.to_string();
        self.url_input.clear();
        self.split_edit = snap.split_routes.join(", ");
        self.split_app_edit.clear();
    }

    fn add_profile_source(&mut self, input: &str, lang: &str) {
        match self.backend.add_url(input) {
            Ok(()) => {
                self.url_input.clear();
                self.toast(i18n::t(lang, "saved"));
            }
            Err(message) => self.toast(message),
        }
    }

    fn open_file_picker(&mut self) {
        let (tx, rx) = mpsc::channel();
        std::thread::spawn(move || {
            let _ = tx.send(pick_profile_file());
        });
        self.file_pick_rx = Some(rx);
    }

    fn poll_file_picker(&mut self, lang: &str) {
        let Some(rx) = self.file_pick_rx.take() else {
            return;
        };
        match rx.try_recv() {
            Ok(Ok(Some(path))) => self.add_profile_source(&path, lang),
            Ok(Ok(None)) => {}
            Ok(Err(())) => self.toast(i18n::t(lang, "file_pick_failed")),
            Err(mpsc::TryRecvError::Empty) => self.file_pick_rx = Some(rx),
            Err(mpsc::TryRecvError::Disconnected) => {
                self.toast(i18n::t(lang, "file_pick_failed"));
            }
        }
    }

    fn open_app_picker(&mut self) {
        let (tx, rx) = mpsc::channel();
        std::thread::spawn(move || {
            let _ = tx.send(pick_file(false));
        });
        self.app_pick_rx = Some(rx);
    }

    /// Adds the app picked from disk to the split-tunnel exclusion list.
    fn poll_app_picker(&mut self, lang: &str) {
        let Some(rx) = self.app_pick_rx.take() else {
            return;
        };
        match rx.try_recv() {
            Ok(Ok(Some(path))) => {
                match self.backend.add_split_app(&path) {
                    Ok(()) => self.toast(i18n::t(lang, "saved")),
                    Err(message) => self.toast(message),
                }
            }
            Ok(Ok(None)) => {}
            Ok(Err(())) => self.toast(i18n::t(lang, "file_pick_failed")),
            Err(mpsc::TryRecvError::Empty) => self.app_pick_rx = Some(rx),
            Err(mpsc::TryRecvError::Disconnected) => {
                self.toast(i18n::t(lang, "file_pick_failed"));
            }
        }
    }

    /// Takes the clipboard text requested by the URL field's Paste menu item.
    fn handle_url_paste(&mut self, ctx: &egui::Context) {
        let Some(at) = self.url_paste_at else {
            return;
        };
        if at.elapsed() > Duration::from_secs(2) {
            self.url_paste_at = None;
            return;
        }
        let pasted = ctx.input(|i| {
            i.events.iter().find_map(|event| match event {
                egui::Event::Paste(text) => Some(text.clone()),
                _ => None,
            })
        });
        if let Some(text) = pasted {
            self.url_paste_at = None;
            let text = text.trim();
            if !text.is_empty() {
                self.url_input.push_str(text);
            }
            self.url_focus_pending = true;
            ctx.request_repaint();
        }
    }
}

impl eframe::App for YaldaApp {
    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        // Grow the whole interface with the window so text stays readable on large screens.
        let view = ctx.content_rect().size() * self.zoom;
        let scale = (view.x / 376.65).min(view.y / 560.0).clamp(1.0, 2.5);
        if (scale - self.zoom).abs() > 0.01 {
            self.zoom = scale;
            ctx.set_zoom_factor(scale);
            ctx.request_repaint();
        }
        if self.flap.is_animating() {
            ctx.request_repaint_after(Duration::from_millis(16));
        } else {
            ctx.request_repaint_after(Duration::from_millis(250));
        }
        let snap = self.backend.snapshot();
        self.handle_url_paste(&ctx);
        self.poll_file_picker(&snap.lang);
        self.poll_app_picker(&snap.lang);
        let dropped: Vec<String> = ctx.input(|i| {
            i.raw
                .dropped_files
                .iter()
                .map(|file| file.path().to_string_lossy().into_owned())
                .collect()
        });
        if !dropped.is_empty() {
            for path in dropped {
                self.add_profile_source(&path, &snap.lang);
            }
            ctx.request_repaint();
        }
        // Escape closes the topmost window, then quits the app.
        if ctx.input(|i| i.key_pressed(egui::Key::Escape)) {
            if self.logs_open {
                self.logs_open = false;
            } else if self.settings_open {
                self.settings_open = false;
            } else if self.donate_open {
                self.donate_open = false;
            } else {
                self.backend.quit();
                ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            }
        }
        let lang = snap.lang.clone();
        let rtl = i18n::norm_lang(&lang) == "fa";
        let align = if rtl { Align::Max } else { Align::Min };

        let rect = ui.max_rect();
        let uv = egui::Rect::from_min_max(egui::pos2(0.0, 0.0), egui::pos2(1.0, 1.0));
        ui.painter()
            .image(self.bg.id(), rect, uv, Color32::from_rgba_unmultiplied(255, 255, 255, 235));
        ui.painter()
            .rect_filled(rect, 0.0, Color32::from_rgba_unmultiplied(253, 243, 230, 30));

        egui::ScrollArea::vertical()
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.add_space(36.0);
                let width = 340.2_f32.min((ui.available_width() - 33.0).max(189.0));
                ui.vertical_centered(|ui| {
                    ui.allocate_ui_with_layout(
                        egui::vec2(width, 0.0),
                        Layout::top_down(align),
                        |ui| {
                            ui.set_width(width);
                            self.main_view(ui, &snap, &lang, rtl, width);
                        },
                    );
                });
                ui.add_space(15.0);
            });

        if self.settings_open {
            self.settings_window(&ctx, &snap, &lang);
        }
        if self.logs_open {
            self.logs_window(&ctx, &snap, &lang);
        }
        if self.donate_open {
            self.donate_window(&ctx, &snap, &lang);
        }

        if let Some((text, at)) = &self.toast {
            if at.elapsed() < Duration::from_secs(2) {
                let text = text.clone();
                let toast_max = (ctx.content_rect().width() - 38.0).clamp(120.0, 300.0);
                #[allow(deprecated)]
                egui::Area::new(egui::Id::new("toast"))
                    .anchor(Align2::CENTER_BOTTOM, egui::vec2(0.0, -19.5))
                    .show(&ctx, |ui| {
                        egui::Frame::new()
                            .fill(Color32::from_rgba_premultiplied(30, 30, 34, 232))
                            .corner_radius(CornerRadius::same(10))
                            .inner_margin(Margin::symmetric(14, 9))
                            .show(ui, |ui| {
                                ui.set_max_width(toast_max);
                                ui.add(
                                    egui::Label::new(
                                        RichText::new(text).size(9.8).color(Color32::WHITE),
                                    )
                                    .wrap(),
                                );
                            });
                    });
            } else {
                self.toast = None;
            }
        }
    }
}

impl YaldaApp {
    fn main_view(&mut self, ui: &mut egui::Ui, snap: &Snapshot, lang: &str, rtl: bool, width: f32) {
        let align = if rtl { Align::Max } else { Align::Min };

        // Header: logo in a gold-rimmed circle and the app name.
        ui.horizontal(|ui| {
            let (rect, _) = ui.allocate_exact_size(egui::vec2(48.0, 48.0), egui::Sense::hover());
            let center = rect.center();
            ui.painter().circle_filled(center, 23.2, Color32::WHITE);
            ui.painter().circle_stroke(
                center,
                23.2,
                Stroke::new(2.0, Color32::from_rgb(212, 175, 55)),
            );
            let logo_rect = egui::Rect::from_center_size(center, egui::vec2(30.0, 27.8));
            ui.painter().image(
                self.logo.id(),
                logo_rect,
                egui::Rect::from_min_max(egui::pos2(0.0, 0.0), egui::pos2(1.0, 1.0)),
                Color32::WHITE,
            );
            ui.add_space(9.0);
            egui::Frame::new()
                .fill(Color32::from_rgba_premultiplied(255, 248, 238, 170))
                .corner_radius(CornerRadius::same(12))
                .inner_margin(Margin::symmetric(10, 6))
                .show(ui, |ui| {
                    ui.label(
                        RichText::new(i18n::t(lang, "app_name"))
                            .size(21.0)
                            .strong()
                            .color(ACCENT),
                    );
                });
        });
        ui.add_space(76.0);

        // Status card.
        card(ui, |ui| {
            ui.with_layout(
                if rtl {
                    Layout::right_to_left(Align::Center)
                } else {
                    Layout::left_to_right(Align::Center)
                },
                |ui| {
                    let dot = match snap.state {
                        ConnState::Connected => SUCCESS,
                        ConnState::Connecting => WARNING,
                        ConnState::Error => DANGER,
                        ConnState::Disconnected => Color32::from_rgb(150, 137, 132),
                    };
                    let (rect, _) =
                        ui.allocate_exact_size(egui::vec2(9.0, 9.0), egui::Sense::hover());
                    ui.painter().circle_filled(rect.center(), 4.1, dot);
                    ui.add_space(6.0);
                    let status_key = match snap.state {
                        ConnState::Connected => "status_connected",
                        ConnState::Connecting => "status_connecting",
                        ConnState::Error => "status_error",
                        ConnState::Disconnected => "status_disconnected",
                    };
                    ui.label(
                        RichText::new(i18n::t(lang, status_key))
                            .size(13.5)
                            .strong()
                            .color(TEXT),
                    );
                },
            );
            ui.add_space(4.5);
            ui.with_layout(Layout::top_down(align), |ui| {
                ui.add(
                    egui::Label::new(RichText::new(&snap.detail).size(9.8).color(MUTED)).wrap(),
                );
                if snap.state == ConnState::Connected && !snap.node.is_empty() {
                    ui.add_space(3.0);
                    let node_layout = if rtl {
                        Layout::right_to_left(Align::Center)
                    } else {
                        Layout::left_to_right(Align::Center)
                    };
                    ui.horizontal(|ui| {
                        ui.with_layout(node_layout, |ui| {
                            ui.label(
                                RichText::new(i18n::t(lang, "node_prefix"))
                                    .size(9.0)
                                    .color(MUTED),
                            );
                            ui.label(RichText::new(&snap.node).size(9.0).color(MUTED));
                        });
                    });
                }
            });
        });

        // Split-flap style connect board.
        ui.add_space(18.0);
        let fill = match snap.state {
            ConnState::Connected => DANGER,
            ConnState::Connecting => Color32::from_rgb(70, 62, 52),
            _ => ACCENT,
        };
        let flap_word = match snap.state {
            ConnState::Connected => "DISCONNECT",
            ConnState::Connecting => "CONNECTING",
            _ => "CONNECT",
        };
        self.flap.set_label(flap_word);
        self.flap.tick(Instant::now());
        if let Some(sound) = self.sound.as_mut() {
            sound.muted = snap.mute_sound;
        }
        if let Some(ev) = self.flap.sound.take() {
            if let Some(sound) = self.sound.as_mut() {
                match ev {
                    SoundEvent::Flap => sound.play_flap(),
                    SoundEvent::Latch => sound.play_latch(),
                }
            }
        }

        let flap_height = 49.5_f32;
        let (rect, response) = ui.allocate_exact_size(egui::vec2(width, flap_height), egui::Sense::click());
        let painter = ui.painter();
        let pad = 6.0_f32;
        let gap = 3.0_f32;
        let count = FLAP_COLUMNS;
        let available = rect.width() - 2.0 * pad;
        let mut cell_w = (available - gap * (count as f32 - 1.0)) / count as f32;
        cell_w = cell_w.min(22.5).max(9.0);
        let cell_h = (cell_w * 1.45).min(rect.height() - 2.0 * pad);
        let cells_w = cell_w * count as f32 + gap * (count as f32 - 1.0);
        let left = rect.left() + (rect.width() - cells_w) / 2.0;
        let top = rect.top() + (rect.height() - cell_h) / 2.0;
        let board_rect = egui::Rect::from_min_size(
            egui::pos2(left - pad, top - pad),
            egui::vec2(cells_w + 2.0 * pad, cell_h + 2.0 * pad),
        );
        painter.rect_filled(board_rect, 7.5, Color32::from_rgb(14, 15, 18));
        painter.rect_stroke(
            board_rect,
            7.5,
            Stroke::new(1.0, FLAP_LINE),
            egui::StrokeKind::Outside,
        );

        let shown_len = self.flap.shown.len();
        let offset = (count as isize - shown_len as isize) / 2;
        for i in 0..count {
            let x = left + i as f32 * (cell_w + gap);
            let cell_rect = egui::Rect::from_min_size(egui::pos2(x, top), egui::vec2(cell_w, cell_h));
            painter.rect_filled(cell_rect, 3.0, Color32::from_rgb(30, 31, 36));
            painter.rect_stroke(
                cell_rect,
                3.0,
                Stroke::new(1.0, Color32::from_rgb(61, 58, 53)),
                egui::StrokeKind::Outside,
            );
            let letter_index = i as isize - offset;
            if letter_index >= 0 && (letter_index as usize) < shown_len {
                let li = letter_index as usize;
                let glyph = self.flap.shown[li];
                let sc = self.flap.scale[li];
                let font_size = (cell_h * 0.62 * sc).max(3.0);
                let center = cell_rect.center();
                painter.text(
                    center,
                    Align2::CENTER_CENTER,
                    String::from(glyph),
                    egui::FontId::new(font_size, egui::FontFamily::Monospace),
                    FLAP_GLYPH,
                );
            }
            let seam_y = cell_rect.center().y;
            painter.line_segment(
                [egui::pos2(cell_rect.left(), seam_y), egui::pos2(cell_rect.right(), seam_y)],
                Stroke::new(1.1, Color32::from_rgba_unmultiplied(0, 0, 0, 204)),
            );
        }
        if response.clicked() {
            match snap.state {
                ConnState::Connected | ConnState::Connecting => self.backend.disconnect(),
                _ => self.backend.connect(false, false),
            }
        }
        // Thin accent bar under the board, like the latch colour of the flap board.
        let (bar_rect, _) = ui.allocate_exact_size(egui::vec2(width, 4.5), egui::Sense::hover());
        let bar_width = if snap.state == ConnState::Connecting { 0.35 } else { 1.0 } * bar_rect.width();
        let bar = egui::Rect::from_min_size(bar_rect.min, egui::vec2(bar_width, 3.0));
        ui.painter().rect_filled(bar, CornerRadius::same(2), fill);

        if snap.state == ConnState::Connected {
            ui.add_space(7.5);
            if secondary_button(ui, &i18n::t(lang, "skip_node"), width).clicked() {
                self.backend.skip_node();
            }
            ui.add_space(4.5);
            if secondary_button(ui, &i18n::t(lang, "skip_profile"), width).clicked() {
                self.backend.skip_profile();
            }
        }


        // Footer icon buttons (same level, centered as a group).
        ui.add_space(24.0);
        let icons_width = 36.0 * 2.0 + 12.0;
        let side_space = ((width - icons_width) / 2.0).max(0.0);
        ui.horizontal(|ui| {
            ui.add_space(side_space);
            if icon_button(ui, &self.settings_icon, 36.0, 0.46, &i18n::t(lang, "settings_button")).clicked() {
                self.open_settings(snap);
            }
            ui.add_space(12.0);
            if icon_button(ui, &self.donate_icon, 36.0, 0.625, &i18n::t(lang, "donate_button")).clicked() {
                self.donate_open = true;
            }
        });
        ui.add_space(6.0);
        ui.with_layout(Layout::top_down(Align::Center), |ui| {
            ui.label(
                RichText::new(i18n::version_label(lang, backend::APP_VERSION))
                    .size(8.6)
                    .color(MUTED),
            );
        });
    }

    fn settings_window(&mut self, ctx: &egui::Context, snap: &Snapshot, lang: &str) {
        let mut open = true;
        let title = i18n::t(lang, "settings_button");
        let rtl = i18n::norm_lang(lang) == "fa";
        let align = if rtl { Align::Max } else { Align::Min };
        let (size, inner_w, inner_h) = modal_size(ctx);
        egui::Window::new(&title)
            .title_bar(false)
            .collapsible(false)
            .resizable(false)
            .anchor(Align2::CENTER_CENTER, egui::vec2(0.0, 0.0))
            .fixed_size(size)
            .frame(modal_frame())
            .show(ctx, |ui| {
                ui.set_width(inner_w);
                ui.set_min_height(inner_h);
                modal_header(ui, &title, rtl, &mut open);
                ui.add_space(6.0);
                egui::ScrollArea::vertical()                    .max_width(inner_w).max_height(inner_h - 7.5).auto_shrink([false, false]).show(ui, |ui| {
                    ui.set_width(inner_w);
                    ui.with_layout(Layout::top_down(align), |ui| {
                        ui.set_width(inner_w);
                        // Language
                        section_title(ui, &i18n::t(lang, "language"), ACCENT);
                        ui.label(RichText::new(i18n::t(lang, "language_hint")).size(9.0).color(MUTED));
                        let mut selected = snap.lang.clone();
                        let selected_label = LANGS
                            .iter()
                            .find(|(code, _)| *code == selected)
                            .map(|(_, label)| *label)
                            .unwrap_or("English");
                        egui::ComboBox::from_id_salt("lang")
                            .selected_text(selected_label)
                            .width(142.5)
                            .show_ui(ui, |ui| {
                                for (code, label) in LANGS {
                                    ui.selectable_value(&mut selected, code.to_string(), label);
                                }
                            });
                        if selected != snap.lang {
                            self.backend.set_lang(&selected);
                        }

                        ui.add_space(9.0);
                        // Ports
                        section_title(ui, &i18n::t(lang, "ports_title"), ACCENT);
                        ui.label(RichText::new(i18n::t(lang, "ports_hint")).size(9.0).color(MUTED));
                        ui.add_space(3.0);
                        ui.horizontal(|ui| {
                            ui.label(RichText::new(i18n::t(lang, "socks_port")).size(9.8).color(TEXT));
                            ui.add(egui::TextEdit::singleline(&mut self.socks_edit).desired_width(60.0));
                            ui.add_space(6.0);
                            ui.label(RichText::new(i18n::t(lang, "http_port")).size(9.8).color(TEXT));
                            ui.add(egui::TextEdit::singleline(&mut self.http_edit).desired_width(60.0));
                        });
                        ui.add_space(3.0);
                        if secondary_small(ui, &i18n::t(lang, "save")).clicked() {
                            let socks = self.socks_edit.trim().parse::<u16>();
                            let http = self.http_edit.trim().parse::<u16>();
                            match (socks, http) {
                                (Ok(socks), Ok(http)) => match self.backend.set_ports(socks, http) {
                                    Ok(()) => self.toast(i18n::t(lang, "saved")),
                                    Err(msg) => self.toast(msg),
                                },
                                _ => self.toast(i18n::t(lang, "port_invalid")),
                            }
                        }

                        ui.add_space(9.0);
                        // LAN sharing and reconnect
                        let mut share = snap.share_lan;
                        if ui
                            .checkbox(&mut share, RichText::new(i18n::t(lang, "share_lan")).size(10.1).color(TEXT))
                            .changed()
                        {
                            self.backend.set_share_lan(share);
                        }
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "share_lan_hint")).size(9.0).color(MUTED)).wrap(),
                        );
                        if share && !snap.lan_ip.is_empty() {
                            ui.label(
                                RichText::new(format!("LAN: {}", snap.lan_ip))
                                    .monospace()
                                    .size(9.0)
                                    .color(TEXT),
                            );
                        }
                        let mut reconnect = snap.auto_reconnect;
                        if ui
                            .checkbox(
                                &mut reconnect,
                                RichText::new(i18n::t(lang, "auto_reconnect")).size(10.1).color(TEXT),
                            )
                            .changed()
                        {
                            self.backend.set_auto_reconnect(reconnect);
                        }
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "auto_reconnect_hint")).size(9.0).color(MUTED)).wrap(),
                        );

                        ui.add_space(6.0);
                        let mut mute_sound = snap.mute_sound;
                        if ui
                            .checkbox(
                                &mut mute_sound,
                                RichText::new(i18n::t(lang, "mute_connect_sound")).size(10.1).color(TEXT),
                            )
                            .changed()
                        {
                            self.backend.set_mute_connect_sound(mute_sound);
                        }
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "mute_connect_sound_hint")).size(9.0).color(MUTED)).wrap(),
                        );

                        ui.add_space(6.0);
                        let mut vpn_mode = snap.vpn_mode;
                        if ui
                            .checkbox(
                                &mut vpn_mode,
                                RichText::new(i18n::t(lang, "vpn_mode")).size(10.1).color(TEXT),
                            )
                            .changed()
                        {
                            self.backend.set_vpn_mode(vpn_mode);
                        }
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "vpn_mode_hint")).size(9.0).color(MUTED)).wrap(),
                        );

                        ui.add_space(6.0);
                        let mut kill_switch = snap.kill_switch;
                        if ui
                            .checkbox(
                                &mut kill_switch,
                                RichText::new(i18n::t(lang, "kill_switch")).size(10.1).color(TEXT),
                            )
                            .changed()
                        {
                            self.backend.set_kill_switch(kill_switch);
                        }
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "kill_switch_hint")).size(9.0).color(MUTED)).wrap(),
                        );

                        ui.add_space(6.0);
                        let mut split_enabled = snap.split_enabled;
                        if ui
                            .checkbox(
                                &mut split_enabled,
                                RichText::new(i18n::t(lang, "split_enable")).size(10.1).color(TEXT),
                            )
                            .changed()
                        {
                            self.backend.set_split_enabled(split_enabled);
                        }
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "split_hint")).size(9.0).color(MUTED)).wrap(),
                        );
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "split_routes_hint")).size(9.0).color(MUTED)).wrap(),
                        );
                        ui.add(
                            egui::TextEdit::singleline(&mut self.split_edit)
                                .desired_width(240.0)
                                .hint_text("192.168.0.0/16, 10.0.0.0/8"),
                        );
                        if secondary_small(ui, &i18n::t(lang, "split_save")).clicked() {
                            match self.backend.set_split_routes(&self.split_edit) {
                                Ok(()) => {
                                    self.split_edit = self.backend.snapshot().split_routes.join(", ");
                                    self.toast(i18n::t(lang, "saved"));
                                }
                                Err(msg) => self.toast(msg),
                            }
                        }
                        ui.add_space(6.0);
                        ui.add(egui::Label::new(RichText::new(i18n::t(lang, "split_apps_hint")).size(9.0).color(MUTED)).wrap());
                        ui.add_space(3.0);
                        let mut remove_app: Option<usize> = None;
                        for (index, app) in snap.split_apps.iter().enumerate() {
                            ui.horizontal(|ui| {
                                ui.add(egui::Label::new(RichText::new(app).size(9.0).monospace().color(TEXT)).wrap());
                                if ui
                                    .small_button(RichText::new(i18n::t(lang, "remove")).size(8.2))
                                    .clicked()
                                {
                                    remove_app = Some(index);
                                }
                            });
                        }
                        if let Some(index) = remove_app {
                            let mut apps = snap.split_apps.clone();
                            if index < apps.len() {
                                apps.remove(index);
                            }
                            match self.backend.set_split_apps(apps) {
                                Ok(()) => self.toast(i18n::t(lang, "saved")),
                                Err(msg) => self.toast(msg),
                            }
                        }
                        if snap.split_apps.is_empty() {
                            ui.label(RichText::new(i18n::t(lang, "split_apps_empty")).size(9.0).color(MUTED));
                        }
                        ui.horizontal(|ui| {
                            ui.add(
                                egui::TextEdit::singleline(&mut self.split_app_edit)
                                    .desired_width(170.0)
                                    .hint_text(i18n::t(lang, "split_app_hint")),
                            );
                            if secondary_small(ui, &i18n::t(lang, "add_app")).clicked() {
                                let input = self.split_app_edit.clone();
                                match self.backend.add_split_app(&input) {
                                    Ok(()) => {
                                        self.split_app_edit.clear();
                                        self.toast(i18n::t(lang, "saved"));
                                    }
                                    Err(msg) => self.toast(msg),
                                }
                            }
                        });
                        ui.horizontal(|ui| {
                            if secondary_small(ui, &i18n::t(lang, "choose_app")).clicked() {
                                self.open_app_picker();
                            }
                        });

                        ui.add_space(9.0);
                        // Profile URLs
                        section_title(ui, &i18n::t(lang, "urls_title"), ACCENT);
                        ui.add(egui::Label::new(RichText::new(i18n::t(lang, "urls_hint")).size(9.0).color(MUTED)).wrap());
                        ui.add_space(3.0);
                        let mut remove_index: Option<usize> = None;
                        let mut toggle: Option<(String, bool)> = None;
                        for (index, url) in snap.profile_urls.iter().enumerate() {
                            ui.horizontal(|ui| {
                                let mut enabled = !snap.disabled_urls.contains(url);
                                if ui.checkbox(&mut enabled, "").changed() {
                                    toggle = Some((url.clone(), enabled));
                                }
                                ui.allocate_ui_with_layout(
                                    egui::vec2(195.0, 0.0),
                                    egui::Layout::top_down(egui::Align::Min),
                                    |ui| {
                                        ui.add(
                                            egui::Label::new(RichText::new(url).size(8.2).monospace().color(TEXT)).wrap(),
                                        );
                                    },
                                );
                                if ui
                                    .small_button(RichText::new(i18n::t(lang, "remove")).size(8.2))
                                    .clicked()
                                {
                                    remove_index = Some(index);
                                }
                            });
                        }
                        if let Some((url, enabled)) = toggle {
                            self.backend.set_url_enabled(&url, enabled);
                        }
                        if let Some(index) = remove_index {
                            let mut urls = snap.profile_urls.clone();
                            if index < urls.len() {
                                urls.remove(index);
                            }
                            match self.backend.set_urls(urls) {
                                Ok(()) => self.toast(i18n::t(lang, "saved")),
                                Err(msg) => self.toast(msg),
                            }
                        }
                        if snap.profile_urls.is_empty() {
                            ui.label(RichText::new(i18n::t(lang, "urls_empty")).size(9.0).color(MUTED));
                        }
                        ui.add_space(3.0);
                        ui.horizontal(|ui| {
                            let url_id = egui::Id::unique("profile_url_input");
                            let url_resp = ui.add(
                                egui::TextEdit::singleline(&mut self.url_input)
                                    .id(url_id)
                                    .desired_width(240.0)
                                    .hint_text(i18n::t(lang, "url_hint")),
                            );
                            if self.url_focus_pending {
                                url_resp.request_focus();
                                self.url_focus_pending = false;
                            }
                            let mut paste_clicked = false;
                            url_resp.context_menu(|ui| {
                                if ui.button(i18n::t(lang, "copy")).clicked() {
                                    ui.ctx().copy_text(self.url_input.clone());
                                    ui.close();
                                }
                                if ui.button(i18n::t(lang, "paste")).clicked() {
                                    paste_clicked = true;
                                    ui.close();
                                }
                                if ui.button(i18n::t(lang, "cut")).clicked() {
                                    ui.ctx().copy_text(self.url_input.clone());
                                    self.url_input.clear();
                                    ui.close();
                                }
                            });
                            if paste_clicked {
                                self.url_paste_at = Some(Instant::now());
                                ctx.memory_mut(|mem| mem.surrender_focus(url_id));
                                ctx.send_viewport_cmd(egui::ViewportCommand::RequestPaste);
                            }
                            if secondary_small(ui, &i18n::t(lang, "add_url")).clicked() {
                                let input = self.url_input.clone();
                                self.add_profile_source(&input, lang);
                            }
                        });
                        ui.horizontal(|ui| {
                            if secondary_small(ui, &i18n::t(lang, "add_file")).clicked() {
                                self.open_file_picker();
                            }
                        });
                        ui.horizontal(|ui| {
                            if secondary_small(ui, &i18n::t(lang, "reset_default")).clicked() {
                                self.backend.reset_urls();
                                self.toast(i18n::t(lang, "saved"));
                            }
                        });
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "urls_drop_hint")).size(8.6).color(MUTED)).wrap(),
                        );

                        ui.add_space(9.0);
                        // About
                        section_title(ui, &i18n::t(lang, "about_title"), ACCENT);
                        ui.add(egui::Label::new(RichText::new(i18n::t(lang, "about_text")).size(9.0).color(MUTED)).wrap());
                        ui.horizontal(|ui| {
                            let layout = if rtl {
                                Layout::right_to_left(Align::Center)
                            } else {
                                Layout::left_to_right(Align::Center)
                            };
                            ui.with_layout(layout, |ui| {
                                ui.label(
                                    RichText::new(i18n::t(lang, "home_hint"))
                                        .size(8.2)
                                        .color(MUTED),
                                );
                                ui.label(RichText::new(&snap.home).size(8.2).monospace().color(MUTED));
                            });
                        });
                        ui.add_space(9.0);
                        // Logs (at the end)
                        section_title(ui, &i18n::t(lang, "logs_title"), ACCENT);
                        ui.horizontal(|ui| {
                            if secondary_small(ui, &i18n::t(lang, "view_log")).clicked() {
                                self.logs_open = true;
                            }
                            if secondary_small(ui, &i18n::t(lang, "clear_log")).clicked() {
                                self.backend.clear_logs();
                                self.toast(i18n::t(lang, "log_cleared"));
                            }
                        });

                        ui.add_space(9.0);
                        if ui
                            .add(
                                egui::Button::new(
                                    RichText::new(i18n::t(lang, "quit")).size(9.8).color(DANGER),
                                )
                                .fill(SECONDARY_FILL)
                                .stroke(Stroke::new(1.0, SECONDARY_LINE))
                                .corner_radius(CornerRadius::same(12)),
                            )
                            .clicked()
                        {
                            self.backend.quit();
                            ui.ctx().send_viewport_cmd(egui::ViewportCommand::Close);
                        }
                    });
                });
            });
        self.settings_open = open;
    }

    fn logs_window(&mut self, ctx: &egui::Context, snap: &Snapshot, lang: &str) {
        let mut open = true;
        let text = snap.logs.join("\n");
        let title = i18n::t(lang, "log_title");
        let rtl = i18n::norm_lang(lang) == "fa";
        let (size, inner_w, inner_h) = modal_size(ctx);
        egui::Window::new(&title)
            .title_bar(false)
            .collapsible(false)
            .resizable(false)
            .fixed_size(size)
            .anchor(Align2::CENTER_CENTER, egui::vec2(0.0, 0.0))
            .frame(modal_frame())
            .show(ctx, |ui| {
                ui.set_width(inner_w);
                ui.set_min_height(inner_h);
                modal_header(ui, &title, rtl, &mut open);
                ui.add_space(6.0);
                egui::ScrollArea::vertical()
                    .stick_to_bottom(true)
                    .max_width(inner_w)
                    .max_height(inner_h - 61.5)
                    .auto_shrink([false, false])
                    .show(ui, |ui| {
                        ui.set_width(inner_w);
                        let mut job = egui::text::LayoutJob::simple(
                            text.clone(),
                            egui::FontId::monospace(8.2),
                            TEXT,
                            inner_w,
                        );
                        job.wrap.break_anywhere = true;
                        ui.add(egui::Label::new(job));
                    });
                ui.add_space(6.0);
                if secondary_small(ui, &i18n::t(lang, "clear_log")).clicked() {
                    self.backend.clear_logs();
                    self.toast(i18n::t(lang, "log_cleared"));
                }
            });
        self.logs_open = open;
    }

    fn donate_window(&mut self, ctx: &egui::Context, _snap: &Snapshot, lang: &str) {
        let mut open = true;
        let title = i18n::t(lang, "donate_button");
        let rtl = i18n::norm_lang(lang) == "fa";
        let align = if rtl { Align::Max } else { Align::Min };
        let (size, inner_w, inner_h) = modal_size(ctx);
        egui::Window::new(&title)
            .title_bar(false)
            .collapsible(false)
            .resizable(false)
            .anchor(Align2::CENTER_CENTER, egui::vec2(0.0, 0.0))
            .fixed_size(size)
            .frame(modal_frame())
            .show(ctx, |ui| {
                ui.set_width(inner_w);
                ui.set_min_height(inner_h);
                modal_header(ui, &title, rtl, &mut open);
                ui.add_space(6.0);
                egui::ScrollArea::vertical().max_width(inner_w).max_height(inner_h - 7.5).auto_shrink([false, false]).show(ui, |ui| {
                    ui.set_width(inner_w);
                    ui.with_layout(Layout::top_down(align), |ui| {
                        ui.set_width(inner_w);
                        ui.label(
                            RichText::new(i18n::t(lang, "donate_heading"))
                                .size(15.0)
                                .strong()
                                .color(Color32::from_rgb(245, 196, 81)),
                        );
                        let _ = ui.label(RichText::new("♥").size(13.5).color(Color32::from_rgb(245, 196, 81)));
                        ui.add_space(3.0);
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "donate_thanks")).size(9.8).color(MUTED)).wrap(),
                        );
                        ui.add_space(7.5);
                        // QR code
                        let qr_size = 180.0_f32;
                        ui.add_space(((ui.available_width() - qr_size) / 2.0).max(0.0));
                        let (rect, _) = ui.allocate_exact_size(egui::vec2(qr_size, qr_size), egui::Sense::hover());
                        ui.painter().rect_filled(rect, 6, Color32::WHITE);
                        ui.painter().image(
                            self.donate_qr.id(),
                            rect.shrink(7.5),
                            egui::Rect::from_min_max(egui::pos2(0.0, 0.0), egui::pos2(1.0, 1.0)),
                            Color32::WHITE,
                        );
                        ui.add_space(7.5);
                        // Address card
                        egui::Frame::new()
                            .fill(CARD)
                            .stroke(Stroke::new(1.0, CARD_LINE))
                            .corner_radius(CornerRadius::same(12))
                            .inner_margin(Margin::same(14))
                            .show(ui, |ui| {
                                ui.set_width(ui.available_width());
                                ui.label(
                                    RichText::new(i18n::t(lang, "donate_address_label"))
                                        .size(9.0)
                                        .strong()
                                        .color(Color32::from_rgb(245, 196, 81)),
                                );
                                ui.add_space(4.5);
                                ui.add(
                                    egui::Label::new(
                                        RichText::new("43QRPZJCEVZcyRouhmyKrNi7faNs5RiaC3CZMh32F8tgha6bDz1GPwGJjyVzajY1udKyYfWL6W5q8i6J9TYNYeB2GMXmCsh")
                                            .size(8.2)
                                            .monospace()
                                            .color(TEXT),
                                    )
                                    .wrap(),
                                );
                                ui.add_space(6.0);
                                if secondary_button(ui, &i18n::t(lang, "donate_copy"), ui.available_width()).clicked() {
                                    ui.ctx().copy_text("43QRPZJCEVZcyRouhmyKrNi7faNs5RiaC3CZMh32F8tgha6bDz1GPwGJjyVzajY1udKyYfWL6W5q8i6J9TYNYeB2GMXmCsh".to_string());
                                    self.toast(i18n::t(lang, "donate_copied"));
                                }
                            });
                        ui.add_space(6.0);
                        ui.add(
                            egui::Label::new(RichText::new(i18n::t(lang, "donate_hint")).size(9.0).color(MUTED)).wrap(),
                        );
                    });
                });
            });
        self.donate_open = open;
    }
}

/// Size of a modal window and its content area, limited to the current screen.
fn modal_size(ctx: &egui::Context) -> (egui::Vec2, f32, f32) {
    let avail = ctx.content_rect().size();
    let size = egui::vec2(
        360.0_f32.min((avail.x - 18.0).max(195.0)),
        675.0_f32.min((avail.y - 18.0).max(180.0)),
    );
    let inner_w = (size.x - 30.0).max(165.0);
    let inner_h = (size.y - 30.0).max(135.0);
    (size, inner_w, inner_h)
}

fn modal_frame() -> egui::Frame {
    egui::Frame::new()
        .fill(MODAL_FILL)
        .stroke(Stroke::new(1.0, CARD_LINE))
        .corner_radius(CornerRadius::same(20))
        .inner_margin(Margin::same(18))
}

fn modal_header(ui: &mut egui::Ui, title: &str, _rtl: bool, open: &mut bool) {
    let close_button = egui::Button::new(RichText::new("×").size(16.5).color(MUTED))
        .frame(false)
        .min_size(egui::vec2(21.0, 21.0));
    ui.horizontal(|ui| {
        ui.label(RichText::new(title).size(13.5).strong().color(TEXT));
        ui.add_space(ui.available_width());
        if ui.add(close_button).clicked() {
            *open = false;
        }
    });
}

fn icon_button(ui: &mut egui::Ui, texture: &TextureHandle, size: f32, icon_scale: f32, hover: &str) -> egui::Response {
    let (rect, response) = ui.allocate_exact_size(egui::vec2(size, size), egui::Sense::click());
    let center = rect.center();
    ui.painter().circle_filled(center, size / 2.0, Color32::from_rgb(255, 251, 244));
    ui.painter().circle_stroke(
        center,
        size / 2.0,
        Stroke::new(1.0, Color32::from_rgba_premultiplied(166, 58, 70, 51)),
    );
    let tex = texture.resolution();
    let aspect = tex[0] as f32 / tex[1].max(1) as f32;
    let max_img = size * icon_scale;
    let (iw, ih) = if aspect >= 1.0 {
        (max_img, max_img / aspect)
    } else {
        (max_img * aspect, max_img)
    };
    ui.painter().image(
        texture.id(),
        egui::Rect::from_center_size(center, egui::vec2(iw, ih)),
        egui::Rect::from_min_max(egui::pos2(0.0, 0.0), egui::pos2(1.0, 1.0)),
        Color32::WHITE,
    );
    response.on_hover_text(hover)
}

fn card(ui: &mut egui::Ui, add: impl FnOnce(&mut egui::Ui)) {
    egui::Frame::new()
        .fill(CARD)
        .stroke(Stroke::new(1.0, CARD_LINE))
        .corner_radius(CornerRadius::same(20))
        .inner_margin(Margin::same(18))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            add(ui);
        });
}

fn section_title(ui: &mut egui::Ui, text: &str, color: Color32) {
    ui.label(RichText::new(text).size(10.1).strong().color(color));
}

fn secondary_button(ui: &mut egui::Ui, text: &str, width: f32) -> egui::Response {
    let button = egui::Button::new(RichText::new(text).size(10.5).color(TEXT))
        .fill(SECONDARY_FILL)
        .stroke(Stroke::new(1.0, SECONDARY_LINE))
        .corner_radius(CornerRadius::same(14))
        .min_size(egui::vec2(width, 31.5));
    ui.add_sized([width, 31.5], button)
}

fn secondary_small(ui: &mut egui::Ui, text: &str) -> egui::Response {
    let button = egui::Button::new(RichText::new(text).size(9.4).color(TEXT))
        .fill(SECONDARY_FILL)
        .stroke(Stroke::new(1.0, SECONDARY_LINE))
        .corner_radius(CornerRadius::same(11));
    ui.add(button)
}

fn configure_fonts(ctx: &egui::Context) {
    let mut fonts = egui::FontDefinitions::default();
    let candidates = [
        "/usr/share/fonts/truetype/vazirmatn/Vazirmatn[wght].ttf",
        "/usr/share/fonts/truetype/vazirmatn/Vazirmatn-Regular.ttf",
        "/usr/share/fonts/truetype/noto/NotoSansArabic-Regular.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
        "/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf",
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
        "C:\\Windows\\Fonts\\tahoma.ttf",
        "C:\\Windows\\Fonts\\segoeui.ttf",
        "C:\\Windows\\Fonts\\msyh.ttc",
        "C:\\Windows\\Fonts\\simsun.ttc",
    ];
    let mut front = Vec::new();
    for (index, path) in candidates.iter().enumerate() {
        let Ok(bytes) = std::fs::read(path) else {
            continue;
        };
        let name = format!("sysfont{index}");
        fonts
            .font_data
            .insert(name.clone(), Arc::new(egui::FontData::from_owned(bytes)));
        fonts
            .families
            .entry(egui::FontFamily::Monospace)
            .or_default()
            .push(name.clone());
        front.push(name);
    }
    // System fonts first for proportional text: the Persian font also covers Latin,
    // so each line is shaped as one run and mixed text keeps the right order.
    let proportional = fonts
        .families
        .entry(egui::FontFamily::Proportional)
        .or_default();
    let defaults = std::mem::take(proportional);
    *proportional = front;
    proportional.extend(defaults);
    ctx.set_fonts(fonts);
}


/// Opens the system file picker in a background thread so the window stays responsive.
/// With `profiles` on it filters for YAML/JSON profiles; otherwise any file can be picked.
/// `Ok(None)` means the user cancelled; `Err(())` means no picker could be opened.
fn pick_file(profiles: bool) -> Result<Option<String>, ()> {
    #[cfg(target_os = "linux")]
    {
        let zenity_args: Vec<&str> = if profiles {
            vec![
                "--file-selection",
                "--title=Yalda VPN",
                "--file-filter=Profiles (*.yaml, *.yml, *.json) | *.yaml *.yml *.json",
            ]
        } else {
            vec!["--file-selection", "--title=Yalda VPN"]
        };
        let zenity = Command::new("zenity").args(&zenity_args).output();
        if let Ok(out) = zenity {
            if out.status.success() {
                let path = String::from_utf8_lossy(&out.stdout).trim().to_string();
                return Ok(if path.is_empty() { None } else { Some(path) });
            }
            if out.status.code() == Some(1) {
                return Ok(None);
            }
        }
        let kdialog_filter = if profiles { "*.yaml *.yml *.json" } else { "*" };
        let kdialog = Command::new("kdialog")
            .args(["--getopenfilename", ".", kdialog_filter])
            .output();
        if let Ok(out) = kdialog {
            if out.status.success() {
                let path = String::from_utf8_lossy(&out.stdout).trim().to_string();
                return Ok(if path.is_empty() { None } else { Some(path) });
            }
            if out.status.code() == Some(1) {
                return Ok(None);
            }
        }
        Err(())
    }
    #[cfg(target_os = "macos")]
    {
        let script = if profiles {
            r#"POSIX path of (choose file with prompt "Choose a YAML profile" of type {"yaml", "yml", "json"})"#
        } else {
            r#"POSIX path of (choose file with prompt "Choose an app")"#
        };
        let out = Command::new("osascript")
            .args(["-e", script])
            .output()
            .map_err(|_| ())?;
        if out.status.success() {
            let path = String::from_utf8_lossy(&out.stdout).trim().to_string();
            return Ok(if path.is_empty() { None } else { Some(path) });
        }
        if out.status.code() == Some(1) {
            return Ok(None);
        }
        Err(())
    }
    #[cfg(windows)]
    {
        let filter = if profiles {
            r#"Profiles (*.yaml;*.yml;*.json)|*.yaml;*.yml;*.json|All files (*.*)|*.*"#
        } else {
            r#"Programs (*.exe)|*.exe|All files (*.*)|*.*"#
        };
        let script = format!(
            r#"Add-Type -AssemblyName System.Windows.Forms; $f = New-Object System.Windows.Forms.OpenFileDialog; $f.Filter='{filter}'; if($f.ShowDialog() -eq 'OK'){{ [Console]::Out.Write($f.FileName) }}"#
        );
        let out = Command::new("powershell")
            .args(["-NoProfile", "-STA", "-Command", &script])
            .output()
            .map_err(|_| ())?;
        if out.status.success() {
            let path = String::from_utf8_lossy(&out.stdout).trim().to_string();
            return Ok(if path.is_empty() { None } else { Some(path) });
        }
        Err(())
    }
    #[cfg(not(any(target_os = "linux", target_os = "macos", windows)))]
    {
        let _ = profiles;
        Err(())
    }
}

fn pick_profile_file() -> Result<Option<String>, ()> {
    pick_file(true)
}
