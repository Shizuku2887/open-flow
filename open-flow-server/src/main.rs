use open_flow_server::{api::app::{self, App}, config::{loader, setting::Settings}, infrastructure::database};
use tracing::info;

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    // 1. 初始化日志
    tracing_subscriber::fmt().init();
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
    // loader::load_info().expect("Info loaded failed");
    // let config: Settings = loader::load_settings().expect("Config loaded failed");

    // 3. 初始化数据库
    // let database_config = config.database;
    // let pool = database::init(database_config).await?;
    // 4. 创建应用状态
    // let state = AppState {
    //     db: pool,
    // };
    // 5. 启动路由服务
    // app::init(state,config.server).await?;
    // App::new(config.database.url).await?;

    Ok(())
}
