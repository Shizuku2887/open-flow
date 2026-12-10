use open_flow_server::{api::app::App, config::{loader, setting::Settings}};
use tracing::info;
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    // 1. 初始化日志
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::new("debug")
        )
        .init();
    
    info!(r#"
   ____                   ______ _               
  / __ \                 |  ____| |              
 | |  | |_ __   ___ _ __ | |__  | | _____      __
 | |  | | '_ \ / _ \ '_ \|  __| | |/ _ \ \ /\ / /
 | |__| | |_) |  __/ | | | |    | | (_) \ V  V / 
  \____/| .__/ \___|_| |_|_|    |_|\___/ \_/\_/  
        | |                                      
        |_|                                                                                                                                                                                                                                                              
    "#);
    
    // 2. 加载配置
    loader::load_info().expect("Info loaded failed");
    let config: Settings = loader::load_settings().expect("Config loaded failed");

    // 3. 启动服务
    App::new(&config.database, &config.flow).await?.serve(config.server).await?;

    Ok(())
}
