//! Casting for the app: the media server receivers stream from, and senders
//! for DLNA renderers and FCast receivers, behind one service.

mod discovery;
mod dlna;
#[cfg(test)]
mod dlna_tests;
mod emit;
mod fcast;
#[cfg(test)]
mod fcast_tests;
mod http;
mod mdns;
pub mod media;
mod service;
mod session;
mod ssdp;
mod status;
mod xml;

pub use discovery::{Device, Kind};
pub use media::MediaServer;
pub use service::CastService;
