use serde::Deserialize;

#[derive(Debug, Deserialize)]
pub struct AppInfo {
    pub package: PackageConfig
}

#[derive(Debug, Deserialize)]
pub struct PackageConfig {
    pub name: String,
    pub version: String
}