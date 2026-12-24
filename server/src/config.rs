use std::collections::HashMap;
use std::fmt;
use std::net::SocketAddr;
use std::path::PathBuf;

use chrono_tz::Tz;

const MIN_INGEST_TOKEN_LEN: usize = 16;

#[derive(Clone)]
pub struct Config {
    pub telegram_bot_token: String,
    pub allowed_chat_id: i64,
    pub ingest_token: String,
    pub database_path: PathBuf,
    pub bind_addr: SocketAddr,
    pub display_timezone: Tz,
}

impl fmt::Debug for Config {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Config")
            .field("telegram_bot_token", &"[REDACTED]")
            .field("allowed_chat_id", &self.allowed_chat_id)
            .field("ingest_token", &"[REDACTED]")
            .field("database_path", &self.database_path)
            .field("bind_addr", &self.bind_addr)
            .field("display_timezone", &self.display_timezone)
            .finish()
    }
}

impl Config {
    pub fn from_env() -> Result<Self, String> {
        let map: HashMap<String, String> = std::env::vars().collect();
        Self::from_map(&map)
    }

    pub fn from_map(vars: &HashMap<String, String>) -> Result<Self, String> {
        let telegram_bot_token = require_non_empty(vars, "TELEGRAM_BOT_TOKEN")?;
        let allowed_chat_id_raw = require_non_empty(vars, "ALLOWED_CHAT_ID")?;
        let allowed_chat_id = allowed_chat_id_raw
            .parse::<i64>()
            .map_err(|_| "ALLOWED_CHAT_ID must be a valid integer".to_string())?;

        let ingest_token = require_non_empty(vars, "INGEST_TOKEN")?;
        if ingest_token.len() < MIN_INGEST_TOKEN_LEN {
            return Err(format!(
                "INGEST_TOKEN must be at least {MIN_INGEST_TOKEN_LEN} characters"
            ));
        }

        let database_path = vars
            .get("DATABASE_PATH")
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from("/data/nibs.db"));

        let bind_raw = vars
            .get("BIND_ADDR")
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .unwrap_or("0.0.0.0:8080");
        let bind_addr = bind_raw
            .parse::<SocketAddr>()
            .map_err(|_| format!("BIND_ADDR must be a valid host:port (got '{bind_raw}')"))?;

        let tz_raw = vars
            .get("DISPLAY_TIMEZONE")
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .unwrap_or("Asia/Jakarta");
        let display_timezone = tz_raw
            .parse::<Tz>()
            .map_err(|_| format!("DISPLAY_TIMEZONE must be a valid IANA zone (got '{tz_raw}')"))?;

        Ok(Self {
            telegram_bot_token,
            allowed_chat_id,
            ingest_token,
            database_path,
            bind_addr,
            display_timezone,
        })
    }
}

fn require_non_empty(vars: &HashMap<String, String>, key: &str) -> Result<String, String> {
    vars.get(key)
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .ok_or_else(|| format!("missing required environment variable: {key}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn base_map() -> HashMap<String, String> {
        HashMap::from([
            ("TELEGRAM_BOT_TOKEN".into(), "123:secret-bot-token".into()),
            ("ALLOWED_CHAT_ID".into(), "987654321".into()),
            ("INGEST_TOKEN".into(), "0123456789abcdef".into()),
        ])
    }

    #[test]
    fn loads_defaults_when_optional_vars_omitted() {
        let cfg = Config::from_map(&base_map()).expect("valid config");
        assert_eq!(cfg.telegram_bot_token, "123:secret-bot-token");
        assert_eq!(cfg.allowed_chat_id, 987654321);
        assert_eq!(cfg.ingest_token, "0123456789abcdef");
        assert_eq!(cfg.database_path, PathBuf::from("/data/nibs.db"));
        assert_eq!(cfg.bind_addr, "0.0.0.0:8080".parse().unwrap());
        assert_eq!(cfg.display_timezone, chrono_tz::Asia::Jakarta);
    }

    #[test]
    fn rejects_missing_or_invalid_required_vars() {
        let mut map = base_map();
        map.remove("TELEGRAM_BOT_TOKEN");
        assert!(Config::from_map(&map).is_err());

        let mut map = base_map();
        map.insert("INGEST_TOKEN".into(), "short".into());
        assert!(Config::from_map(&map).is_err());

        let mut map = base_map();
        map.insert("ALLOWED_CHAT_ID".into(), "not-a-number".into());
        assert!(Config::from_map(&map).is_err());

        let mut map = base_map();
        map.insert("DISPLAY_TIMEZONE".into(), "Mars/Phobos".into());
        assert!(Config::from_map(&map).is_err());
    }

    #[test]
    fn debug_output_redacts_secrets() {
        let cfg = Config::from_map(&base_map()).expect("valid config");
        let debug_str = format!("{cfg:?}");
        assert!(!debug_str.contains("secret-bot-token"));
        assert!(!debug_str.contains("0123456789abcdef"));
        assert!(debug_str.contains("[REDACTED]"));
    }
}
