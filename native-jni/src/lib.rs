//! The JNI glue between Yalda VPN and Concord's C ABI.

#[cfg(target_os = "android")]
mod concord;
#[cfg(target_os = "android")]
mod glue;
#[cfg(target_os = "android")]
mod logcat;
mod open;
