use std::fmt;
use std::time::Duration;

use async_trait::async_trait;
use serde::{Deserialize, Serialize};
use serde_json::json;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CopyTextButton {
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InlineButton {
    pub text: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub callback_data: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub copy_text: Option<CopyTextButton>,
}

impl InlineButton {
    pub fn callback(text: impl Into<String>, data: impl Into<String>) -> Self {
        Self {
            text: text.into(),
            callback_data: Some(data.into()),
            copy_text: None,
        }
    }

    pub fn copy_text(text: impl Into<String>, copy: impl Into<String>) -> Self {
        Self {
            text: text.into(),
            callback_data: None,
            copy_text: Some(CopyTextButton { text: copy.into() }),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BotCommand {
    pub command: String,
    pub description: String,
}

pub type InlineKeyboard = Vec<Vec<InlineButton>>;

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct Update {
    pub update_id: i64,
    pub message: Option<Message>,
    pub callback_query: Option<CallbackQuery>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct Message {
    pub message_id: i64,
    pub chat: Chat,
    pub text: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct Chat {
    pub id: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct CallbackQuery {
    pub id: String,
    pub message: Option<Message>,
    pub data: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TelegramError(pub String);

impl fmt::Display for TelegramError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for TelegramError {}

#[async_trait]
pub trait TelegramClient: Send + Sync {
    async fn get_updates(
        &self,
        offset: Option<i64>,
        timeout_secs: u64,
    ) -> Result<Vec<Update>, TelegramError>;

    async fn send_message(
        &self,
        chat_id: i64,
        html: &str,
        keyboard: Option<InlineKeyboard>,
    ) -> Result<i64, TelegramError>;

    async fn edit_message_reply_markup(
        &self,
        chat_id: i64,
        message_id: i64,
        keyboard: InlineKeyboard,
    ) -> Result<(), TelegramError>;

    async fn edit_message_text(
        &self,
        chat_id: i64,
        message_id: i64,
        html: &str,
        keyboard: Option<InlineKeyboard>,
    ) -> Result<(), TelegramError>;

    async fn answer_callback_query(
        &self,
        callback_id: &str,
        text: &str,
    ) -> Result<(), TelegramError>;

    async fn set_my_commands(&self, _commands: &[BotCommand]) -> Result<(), TelegramError> {
        Ok(())
    }
}

#[derive(Deserialize)]
struct ApiResponse<T> {
    ok: bool,
    result: Option<T>,
    description: Option<String>,
}

#[derive(Deserialize)]
struct SentMessage {
    message_id: i64,
}

#[derive(Clone)]
pub struct ReqwestTelegramClient {
    http: reqwest::Client,
    bot_token: String,
    base_url: String,
}

impl fmt::Debug for ReqwestTelegramClient {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ReqwestTelegramClient")
            .field("bot_token", &"[REDACTED]")
            .field("base_url", &self.base_url)
            .finish()
    }
}

impl ReqwestTelegramClient {
    pub fn new(bot_token: String) -> Result<Self, TelegramError> {
        let http = reqwest::Client::builder()
            .timeout(Duration::from_secs(35))
            .build()
            .map_err(|_| TelegramError("failed to initialize HTTP client".into()))?;
        Ok(Self {
            http,
            bot_token,
            base_url: "https://api.telegram.org".to_string(),
        })
    }

    fn endpoint(&self, method: &str) -> String {
        format!("{}/bot{}/{}", self.base_url, self.bot_token, method)
    }

    async fn post_json<T: for<'de> Deserialize<'de>>(
        &self,
        method: &str,
        payload: serde_json::Value,
    ) -> Result<T, TelegramError> {
        // Never include reqwest's Display error directly since it can embed the URL containing the bot token.
        let resp = self
            .http
            .post(self.endpoint(method))
            .json(&payload)
            .send()
            .await
            .map_err(|e| {
                let kind = if e.is_timeout() {
                    "timeout"
                } else if e.is_connect() {
                    "connect"
                } else {
                    "network"
                };
                TelegramError(format!("telegram {method} {kind} error"))
            })?;

        let status = resp.status();
        let body: ApiResponse<T> = resp
            .json()
            .await
            .map_err(|_| TelegramError(format!("telegram {method} invalid JSON (HTTP {status})")))?;

        if !body.ok {
            let desc = body
                .description
                .unwrap_or_else(|| format!("HTTP {status}"));
            return Err(TelegramError(format!("telegram {method} failed: {desc}")));
        }

        body.result
            .ok_or_else(|| TelegramError(format!("telegram {method} missing result field")))
    }

    async fn post_edit(
        &self,
        method: &str,
        payload: serde_json::Value,
    ) -> Result<(), TelegramError> {
        match self.post_json::<serde_json::Value>(method, payload).await {
            Ok(_) => Ok(()),
            Err(err) if err.0.to_ascii_lowercase().contains("message is not modified") => Ok(()),
            Err(err) => Err(err),
        }
    }
}

#[async_trait]
impl TelegramClient for ReqwestTelegramClient {
    async fn get_updates(
        &self,
        offset: Option<i64>,
        timeout_secs: u64,
    ) -> Result<Vec<Update>, TelegramError> {
        let mut payload = json!({
            "timeout": timeout_secs,
            "allowed_updates": ["message", "callback_query"]
        });
        if let Some(off) = offset {
            payload["offset"] = json!(off);
        }
        self.post_json("getUpdates", payload).await
    }

    async fn send_message(
        &self,
        chat_id: i64,
        html: &str,
        keyboard: Option<InlineKeyboard>,
    ) -> Result<i64, TelegramError> {
        let mut payload = json!({
            "chat_id": chat_id,
            "text": html,
            "parse_mode": "HTML",
            "disable_web_page_preview": true
        });
        if let Some(rows) = keyboard {
            payload["reply_markup"] = json!({ "inline_keyboard": rows });
        }
        let sent: SentMessage = self.post_json("sendMessage", payload).await?;
        Ok(sent.message_id)
    }

    async fn edit_message_reply_markup(
        &self,
        chat_id: i64,
        message_id: i64,
        keyboard: InlineKeyboard,
    ) -> Result<(), TelegramError> {
        let payload = json!({
            "chat_id": chat_id,
            "message_id": message_id,
            "reply_markup": { "inline_keyboard": keyboard }
        });
        self.post_edit("editMessageReplyMarkup", payload).await
    }

    async fn edit_message_text(
        &self,
        chat_id: i64,
        message_id: i64,
        html: &str,
        keyboard: Option<InlineKeyboard>,
    ) -> Result<(), TelegramError> {
        let mut payload = json!({
            "chat_id": chat_id,
            "message_id": message_id,
            "text": html,
            "parse_mode": "HTML",
            "disable_web_page_preview": true
        });
        if let Some(rows) = keyboard {
            payload["reply_markup"] = json!({ "inline_keyboard": rows });
        }
        self.post_edit("editMessageText", payload).await
    }

    async fn answer_callback_query(
        &self,
        callback_id: &str,
        text: &str,
    ) -> Result<(), TelegramError> {
        let payload = json!({
            "callback_query_id": callback_id,
            "text": text
        });
        let _: bool = self.post_json("answerCallbackQuery", payload).await?;
        Ok(())
    }

    async fn set_my_commands(&self, commands: &[BotCommand]) -> Result<(), TelegramError> {
        let payload = json!({ "commands": commands });
        let _: bool = self.post_json("setMyCommands", payload).await?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inline_button_serializes_only_selected_action() {
        let cb = serde_json::to_value(InlineButton::callback("Clear", "clear")).unwrap();
        assert_eq!(cb, json!({ "text": "Clear", "callback_data": "clear" }));

        let copy = serde_json::to_value(InlineButton::copy_text("Copy total", "Rp996.121")).unwrap();
        assert_eq!(
            copy,
            json!({ "text": "Copy total", "copy_text": { "text": "Rp996.121" } })
        );
    }
}
