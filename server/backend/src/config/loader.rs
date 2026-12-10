use crate::config::app_info::AppInfo;
use super::setting::Settings;
use config::{Config, ConfigError};
use tracing::info;


pub fn load_settings() -> Result<Settings, ConfigError> {
    let settings = Config::builder()
        .add_source(config::File::with_name("config/default"))
        .build()?;

    settings.try_deserialize()
}

pub fn load_info() -> Result<(), ConfigError> {
    let app_info_config = Config::builder()
        .add_source(config::File::with_name("Cargo"))
        .build()?;

    let app_info: AppInfo = app_info_config.try_deserialize().expect("app_info_config deserialize failed");
    
    info!("{} ver {}",app_info.package.name,app_info.package.version);

    Ok(())
}