use open_flow_server::{api::router, config::{loader, setting::Settings}, infrastructure::database, state::AppState};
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
    loader::load_info().expect("Info loaded failed");
    let config: Settings = loader::load_settings().expect("Config loaded failed");
    // 3. 初始化数据库
    let database_config = config.database;
    let pool = database::init(database_config).await?;
    // 4. 创建应用状态
    let state = AppState {
        db: pool,
    };
    // 5. 注册路由
    let app = router::init(state).await?;
    let addr = [config.server.host,config.server.port].join(":");
    let listener = tokio::net::TcpListener::bind(addr).await?;
    
    // 6. 启动 HTTP 服务
    axum::serve(listener, app).await?;

    Ok(())
}
