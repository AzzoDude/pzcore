mod mapzones;
mod priority;
mod scope;
mod service;

pub use mapzones::parse_file as parse_mapzones_file;
pub use scope::text_scope;
pub use service::{LoadPlugin, LoadService};
