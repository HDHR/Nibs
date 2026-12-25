use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::sync::Arc;
use std::time::Duration;

use tokio::net::TcpListener;
use tokio::sync::watch;

use nibs_server::api::{build_router, AppState};
use nibs_server::bot::{run_polling_loop, run_retry_loop, BotHandler};
use nibs_server::config::Config;
use nibs_server::db::Store;
use nibs_server::telegram::ReqwestTelegramClient;

fn run_healthcheck() -> i32 {
    let port = std::env::var("BIND_ADDR")
        .ok()
        .and_then(|s| s.parse::<SocketAddr>().ok())
        .map(|a| a.port())
        .unwrap_or(8080);
    let addr: SocketAddr = ([127, 0, 0, 1], port).into();
    let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_secs(2)) else {
        return 1;
    };
    let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));
    if stream
        .write_all(b"GET /healthz HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n")
        .is_err()
    {
        return 1;
    }
    let mut buf = [0u8; 64];
    match stream.read(&mut buf) {
        Ok(n) if n > 0 => {
            let head = String::from_utf8_lossy(&buf[..n]);
            if head.starts_with("HTTP/1.0 200") || head.starts_with("HTTP/1.1 200") {
                0
            } else {
                1
            }
        }
        _ => 1,
    }
}

async fn shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };

    #[cfg(unix)]
    let terminate = async {
        if let Ok(mut sig) =
            tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        {
            sig.recv().await;
        }
    };

    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();

    tokio::select! {
        _ = ctrl_c => {},
        _ = terminate => {},
    }
}

#[tokio::main]
async fn main() {
    if std::env::args().nth(1).as_deref() == Some("--healthcheck") {
        std::process::exit(run_healthcheck());
    }

    let config = match Config::from_env() {
        Ok(cfg) => cfg,
        Err(err) => {
            eprintln!("nibs-server config error: {err}");
            std::process::exit(1);
        }
    };

    let store = match Store::open(&config.database_path) {
        Ok(s) => s,
        Err(err) => {
            eprintln!("nibs-server database error: {err}");
            std::process::exit(1);
        }
    };

    let telegram = match ReqwestTelegramClient::new(config.telegram_bot_token.clone()) {
        Ok(client) => client,
        Err(err) => {
            eprintln!("nibs-server telegram init error: {err}");
            std::process::exit(1);
        }
    };

    let bot = BotHandler::new(
        store.clone(),
        telegram.clone(),
        config.allowed_chat_id,
        config.display_timezone,
    );

    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let cmd_bot = bot.clone();
    tokio::spawn(async move {
        cmd_bot.register_commands().await;
    });
    let poll_handle = tokio::spawn(run_polling_loop(
        bot.clone(),
        store.clone(),
        telegram,
        shutdown_rx.clone(),
    ));
    let retry_handle = tokio::spawn(run_retry_loop(bot.clone(), shutdown_rx));

    let state = Arc::new(AppState {
        store,
        bot,
        ingest_token: config.ingest_token,
    });
    let app = build_router(state);

    let listener = match TcpListener::bind(config.bind_addr).await {
        Ok(l) => l,
        Err(err) => {
            eprintln!("nibs-server bind error on {}: {err}", config.bind_addr);
            std::process::exit(1);
        }
    };
    println!("nibs-server listening on {}", config.bind_addr);

    if let Err(err) = axum::serve(listener, app)
        .with_graceful_shutdown(async move {
            shutdown_signal().await;
            let _ = shutdown_tx.send(true);
        })
        .await
    {
        eprintln!("nibs-server HTTP error: {err}");
    }

    let _ = tokio::time::timeout(Duration::from_secs(5), poll_handle).await;
    let _ = tokio::time::timeout(Duration::from_secs(2), retry_handle).await;
}
