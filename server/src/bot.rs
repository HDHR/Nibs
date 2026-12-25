use std::collections::HashSet;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use chrono_tz::Tz;
use tokio::sync::watch;

use crate::db::{Store, TransactionRow};
use crate::format::{
    format_alert_html, format_idr, format_recent_label, format_total_html_chunks,
    format_total_plain,
};
use crate::telegram::{
    BotCommand, CallbackQuery, InlineButton, InlineKeyboard, Message, TelegramClient,
    TelegramError, Update,
};

const DEFAULT_RECENT_LIMIT: usize = 10;
const MAX_RECENT_LIMIT: usize = 25;
const TELEGRAM_MAX_MESSAGE_CHARS: usize = 4096;
const TELEGRAM_COPY_TEXT_MAX_UNITS: usize = 256;
const HELP_TEXT: &str = "<b>Nibs Bot</b>\n\n\
• Tap <b>Include / Selected</b> on any alert to add or remove it.\n\
• /recent [N] — toggle from the latest transactions (1–25, default 10)\n\
• /total or /sum — copy-ready breakdown and total\n\
• /clear — clear current selection\n\
• /help — show this guide";

struct InFlightGuard {
    set: Arc<Mutex<HashSet<i64>>>,
    id: i64,
}

impl Drop for InFlightGuard {
    fn drop(&mut self) {
        if let Ok(mut guard) = self.set.lock() {
            guard.remove(&self.id);
        }
    }
}

#[derive(Clone)]
pub struct BotHandler<C: TelegramClient> {
    store: Store,
    telegram: C,
    allowed_chat_id: i64,
    display_timezone: Tz,
    in_flight_alerts: Arc<Mutex<HashSet<i64>>>,
}

impl<C: TelegramClient> BotHandler<C> {
    pub fn new(
        store: Store,
        telegram: C,
        allowed_chat_id: i64,
        display_timezone: Tz,
    ) -> Self {
        Self {
            store,
            telegram,
            allowed_chat_id,
            display_timezone,
            in_flight_alerts: Arc::new(Mutex::new(HashSet::new())),
        }
    }

    pub fn default_commands() -> Vec<BotCommand> {
        vec![
            BotCommand {
                command: "recent".to_string(),
                description: "Pick from latest transactions".to_string(),
            },
            BotCommand {
                command: "total".to_string(),
                description: "Show selected total and breakdown".to_string(),
            },
            BotCommand {
                command: "sum".to_string(),
                description: "Alias for /total".to_string(),
            },
            BotCommand {
                command: "clear".to_string(),
                description: "Clear current selection".to_string(),
            },
            BotCommand {
                command: "help".to_string(),
                description: "Show command guide".to_string(),
            },
        ]
    }

    pub async fn register_commands(&self) {
        if let Err(err) = self
            .telegram
            .set_my_commands(&Self::default_commands())
            .await
        {
            eprintln!("nibs-server: failed to register bot commands: {err}");
        }
    }

    pub fn alert_keyboard(row: &TransactionRow) -> InlineKeyboard {
        let label = if row.selected {
            "✅ Selected"
        } else {
            "⬜ Include"
        };
        vec![vec![InlineButton::callback(label, format!("t:{}", row.id))]]
    }

    pub fn total_keyboard(items: &[TransactionRow]) -> InlineKeyboard {
        let total: i64 = items
            .iter()
            .map(|r| r.amount_idr)
            .fold(0i64, i64::saturating_add);
        let total_text = format_idr(total);
        let plain_breakdown = format_total_plain(items);

        let mut copy_row = vec![InlineButton::copy_text("📋 Copy total", total_text)];
        if plain_breakdown.encode_utf16().count() <= TELEGRAM_COPY_TEXT_MAX_UNITS {
            copy_row.push(InlineButton::copy_text("📄 Copy list", plain_breakdown));
        }

        vec![
            copy_row,
            vec![
                InlineButton::callback("Clear", "clear"),
                InlineButton::callback("Refresh", "ref"),
            ],
        ]
    }

    fn recent_keyboard(&self, items: &[TransactionRow], limit: usize) -> InlineKeyboard {
        let mut rows: InlineKeyboard = items
            .iter()
            .map(|item| {
                vec![InlineButton::callback(
                    format_recent_label(&item.merchant, item.amount_idr, item.selected),
                    format!("r:{}:{limit}", item.id),
                )]
            })
            .collect();

        let (count, total) = self.store.selected_summary().unwrap_or((0, 0));
        let total_label = if count == 0 {
            "Total".to_string()
        } else {
            format!("Total ({})", format_idr(total))
        };
        rows.push(vec![
            InlineButton::callback(total_label, "sum"),
            InlineButton::callback("Clear", format!("rclear:{limit}")),
        ]);
        rows
    }

    pub async fn send_transaction_alert(&self, row: &TransactionRow) -> Result<i64, TelegramError> {
        let html = format_alert_html(
            &row.merchant,
            row.amount_idr,
            row.posted_at_millis,
            self.display_timezone,
        );
        self.telegram
            .send_message(self.allowed_chat_id, &html, Some(Self::alert_keyboard(row)))
            .await
    }

    /// Sends a transaction alert at most once across concurrent ingest and retry tasks,
    /// marking the row notified in SQLite before releasing the in-flight guard.
    /// Returns `Ok(None)` if another task is already sending the alert.
    pub async fn try_notify_transaction(
        &self,
        row: &TransactionRow,
    ) -> Result<Option<i64>, TelegramError> {
        {
            let mut in_flight = self
                .in_flight_alerts
                .lock()
                .map_err(|_| TelegramError("in-flight lock poisoned".to_string()))?;
            if !in_flight.insert(row.id) {
                return Ok(None);
            }
        }
        let _guard = InFlightGuard {
            set: Arc::clone(&self.in_flight_alerts),
            id: row.id,
        };
        if self.store.is_notified(row.id).unwrap_or(false) {
            return Ok(None);
        }

        let msg_id = self.send_transaction_alert(row).await?;
        if let Err(err) = self.store.mark_notified(row.id, Some(msg_id)) {
            eprintln!("nibs-server: failed to mark row {} notified: {err}", row.id);
        }
        Ok(Some(msg_id))
    }

    pub async fn send_test_message(&self) -> Result<i64, TelegramError> {
        self.telegram
            .send_message(
                self.allowed_chat_id,
                "Nibs bridge connected successfully.",
                None,
            )
            .await
    }

    pub async fn retry_unnotified(&self) {
        let pending = match self.store.list_unnotified(20) {
            Ok(rows) => rows,
            Err(err) => {
                eprintln!("nibs-server: failed to load unnotified rows: {err}");
                return;
            }
        };
        for row in pending {
            if let Err(err) = self.try_notify_transaction(&row).await {
                eprintln!("nibs-server: retry alert failed for row {}: {err}", row.id);
                break;
            }
        }
    }

    pub async fn handle_update(&self, update: Update) {
        if let Some(msg) = update.message {
            if msg.chat.id == self.allowed_chat_id {
                self.handle_message(msg).await;
            }
        } else if let Some(cb) = update.callback_query {
            let authorized = cb
                .message
                .as_ref()
                .map(|m| m.chat.id == self.allowed_chat_id)
                .unwrap_or(false);
            if authorized {
                self.handle_callback(cb).await;
            }
        }

        // Always advance update_id even for unauthorized updates so they never replay.
        let next_id = update.update_id;
        let should_write = match self.store.get_last_update_id() {
            Ok(Some(prev)) => next_id > prev,
            Ok(None) => true,
            Err(_) => false,
        };
        if should_write {
            if let Err(err) = self.store.set_last_update_id(next_id) {
                eprintln!("nibs-server: failed to save last_update_id: {err}");
            }
        }
    }

    async fn handle_message(&self, msg: Message) {
        let Some(raw_text) = msg.text.as_deref() else {
            return;
        };
        let mut parts = raw_text.trim().split_whitespace();
        let Some(cmd_raw) = parts.next() else {
            return;
        };
        // Strip optional "@botusername" suffix in commands.
        let cmd = cmd_raw.split('@').next().unwrap_or(cmd_raw);

        match cmd {
            "/start" | "/help" => {
                let _ = self
                    .telegram
                    .send_message(self.allowed_chat_id, HELP_TEXT, None)
                    .await;
            }
            "/total" | "/sum" => {
                self.send_total_message().await;
            }
            "/recent" => {
                let limit = parts
                    .next()
                    .and_then(|s| s.parse::<usize>().ok())
                    .unwrap_or(DEFAULT_RECENT_LIMIT)
                    .clamp(1, MAX_RECENT_LIMIT);
                self.send_recent_message(limit).await;
            }
            "/clear" => {
                let _ = self.store.clear_selection();
                let _ = self
                    .telegram
                    .send_message(self.allowed_chat_id, "Cleared selection.", None)
                    .await;
            }
            _ => {}
        }
    }

    async fn handle_callback(&self, cb: CallbackQuery) {
        let Some(msg) = cb.message else {
            return;
        };
        let data = cb.data.as_deref().unwrap_or("");
        let toast = if let Some(id_str) = data.strip_prefix("t:") {
            self.handle_alert_toggle(id_str, msg.message_id).await
        } else if let Some(rest) = data.strip_prefix("r:") {
            self.handle_recent_toggle(rest, msg.message_id).await
        } else if let Some(limit_str) = data.strip_prefix("rclear:") {
            let _ = self.store.clear_selection();
            let limit = limit_str
                .parse::<usize>()
                .unwrap_or(DEFAULT_RECENT_LIMIT)
                .clamp(1, MAX_RECENT_LIMIT);
            if let Ok(items) = self.store.list_recent(limit) {
                let kb = self.recent_keyboard(&items, limit);
                let _ = self
                    .telegram
                    .edit_message_reply_markup(self.allowed_chat_id, msg.message_id, kb)
                    .await;
            }
            "Selection cleared".to_string()
        } else if data == "sum" {
            self.send_total_message().await;
            self.selection_toast()
        } else if data == "clear" {
            let _ = self.store.clear_selection();
            if let Err(err) = self
                .telegram
                .edit_message_text(
                    self.allowed_chat_id,
                    msg.message_id,
                    "No transactions selected.",
                    None,
                )
                .await
            {
                eprintln!("nibs-server: clear edit failed: {err}");
            }
            "Selection cleared".to_string()
        } else if data == "ref" {
            if let Ok(items) = self.store.list_selected() {
                let chunks = format_total_html_chunks(&items, TELEGRAM_MAX_MESSAGE_CHARS);
                let kb = if items.is_empty() {
                    None
                } else {
                    Some(Self::total_keyboard(&items))
                };
                if chunks.len() == 1 {
                    if let Err(err) = self
                        .telegram
                        .edit_message_text(self.allowed_chat_id, msg.message_id, &chunks[0], kb)
                        .await
                    {
                        eprintln!("nibs-server: ref edit failed: {err}");
                    }
                } else {
                    for (idx, chunk) in chunks.iter().enumerate() {
                        let chunk_kb = if idx + 1 == chunks.len() {
                            kb.clone()
                        } else {
                            None
                        };
                        let res = if idx == 0 {
                            self.telegram
                                .edit_message_text(
                                    self.allowed_chat_id,
                                    msg.message_id,
                                    chunk,
                                    None,
                                )
                                .await
                        } else {
                            self.telegram
                                .send_message(self.allowed_chat_id, chunk, chunk_kb)
                                .await
                                .map(|_| ())
                        };
                        if let Err(err) = res {
                            eprintln!("nibs-server: ref chunk {idx} failed: {err}");
                        }
                    }
                }
            }
            self.selection_toast()
        } else {
            return;
        };

        if let Err(err) = self.telegram.answer_callback_query(&cb.id, &toast).await {
            eprintln!("nibs-server: answer_callback_query failed: {err}");
        }
    }

    async fn handle_alert_toggle(&self, id_str: &str, message_id: i64) -> String {
        let Ok(id) = id_str.parse::<i64>() else {
            return "Invalid transaction".to_string();
        };
        match self.store.toggle_selected(id) {
            Ok(Some(updated)) => {
                if let Err(err) = self
                    .telegram
                    .edit_message_reply_markup(
                        self.allowed_chat_id,
                        message_id,
                        Self::alert_keyboard(&updated),
                    )
                    .await
                {
                    eprintln!("nibs-server: alert toggle markup edit failed: {err}");
                }
                self.selection_toast()
            }
            Ok(None) => "Transaction not found".to_string(),
            Err(_) => "Could not update selection".to_string(),
        }
    }

    async fn handle_recent_toggle(&self, rest: &str, message_id: i64) -> String {
        let mut parts = rest.split(':');
        let Some(id) = parts.next().and_then(|s| s.parse::<i64>().ok()) else {
            return "Invalid transaction".to_string();
        };
        let limit = parts
            .next()
            .and_then(|s| s.parse::<usize>().ok())
            .unwrap_or(DEFAULT_RECENT_LIMIT)
            .clamp(1, MAX_RECENT_LIMIT);

        match self.store.toggle_selected(id) {
            Ok(Some(_)) => {
                if let Ok(items) = self.store.list_recent(limit) {
                    let kb = self.recent_keyboard(&items, limit);
                    if let Err(err) = self
                        .telegram
                        .edit_message_reply_markup(self.allowed_chat_id, message_id, kb)
                        .await
                    {
                        eprintln!("nibs-server: recent toggle markup edit failed: {err}");
                    }
                }
                self.selection_toast()
            }
            Ok(None) => "Transaction not found".to_string(),
            Err(_) => "Could not update selection".to_string(),
        }
    }

    async fn send_recent_message(&self, limit: usize) {
        let items = match self.store.list_recent(limit) {
            Ok(rows) => rows,
            Err(_) => return,
        };
        if items.is_empty() {
            if let Err(err) = self
                .telegram
                .send_message(self.allowed_chat_id, "No transactions recorded yet.", None)
                .await
            {
                eprintln!("nibs-server: send_recent empty failed: {err}");
            }
            return;
        }
        let kb = self.recent_keyboard(&items, limit);
        let text = format!("<b>Recent transactions ({})</b>\nTap to toggle selection:", items.len());
        if let Err(err) = self
            .telegram
            .send_message(self.allowed_chat_id, &text, Some(kb))
            .await
        {
            eprintln!("nibs-server: send_recent failed: {err}");
        }
    }

    async fn send_total_message(&self) {
        let items = match self.store.list_selected() {
            Ok(rows) => rows,
            Err(_) => return,
        };
        let chunks = format_total_html_chunks(&items, TELEGRAM_MAX_MESSAGE_CHARS);
        let kb = if items.is_empty() {
            None
        } else {
            Some(Self::total_keyboard(&items))
        };
        for (idx, chunk) in chunks.iter().enumerate() {
            let chunk_kb = if idx + 1 == chunks.len() {
                kb.clone()
            } else {
                None
            };
            if let Err(err) = self
                .telegram
                .send_message(self.allowed_chat_id, chunk, chunk_kb)
                .await
            {
                eprintln!("nibs-server: send_total chunk {idx} failed: {err}");
            }
        }
    }

    fn selection_toast(&self) -> String {
        match self.store.selected_summary() {
            Ok((0, _)) => "No items selected".to_string(),
            Ok((count, total)) => format!("{count} selected · {}", format_idr(total)),
            Err(_) => "Updated".to_string(),
        }
    }
}

pub async fn run_polling_loop<C: TelegramClient>(
    handler: BotHandler<C>,
    store: Store,
    telegram: C,
    mut shutdown: watch::Receiver<bool>,
) {
    loop {
        if *shutdown.borrow() {
            break;
        }
        let offset = store.get_last_update_id().ok().flatten().map(|id| id + 1);
        tokio::select! {
            _ = shutdown.changed() => {
                if *shutdown.borrow() {
                    break;
                }
            }
            res = telegram.get_updates(offset, 25) => {
                match res {
                    Ok(updates) => {
                        for update in updates {
                            handler.handle_update(update).await;
                        }
                    }
                    Err(err) => {
                        eprintln!("nibs-server: polling error: {err}");
                        tokio::select! {
                            _ = shutdown.changed() => break,
                            _ = tokio::time::sleep(Duration::from_secs(3)) => {}
                        }
                    }
                }
            }
        }
    }
}

pub async fn run_retry_loop<C: TelegramClient>(
    handler: BotHandler<C>,
    mut shutdown: watch::Receiver<bool>,
) {
    let mut ticker = tokio::time::interval(Duration::from_secs(30));
    loop {
        tokio::select! {
            _ = shutdown.changed() => {
                if *shutdown.borrow() {
                    break;
                }
            }
            _ = ticker.tick() => {
                handler.retry_unnotified().await;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::NewTransaction;
    use crate::telegram::Chat;
    use std::sync::{Arc, Mutex};

    #[derive(Default, Clone)]
    struct FakeTelegram {
        sent: Arc<Mutex<Vec<(i64, String, Option<InlineKeyboard>)>>>,
        edited_markup: Arc<Mutex<Vec<(i64, i64, InlineKeyboard)>>>,
        edited_text: Arc<Mutex<Vec<(i64, i64, String, Option<InlineKeyboard>)>>>,
        answers: Arc<Mutex<Vec<(String, String)>>>,
        commands: Arc<Mutex<Vec<BotCommand>>>,
        next_msg_id: Arc<Mutex<i64>>,
    }

    #[async_trait::async_trait]
    impl TelegramClient for FakeTelegram {
        async fn get_updates(
            &self,
            _offset: Option<i64>,
            _timeout_secs: u64,
        ) -> Result<Vec<Update>, TelegramError> {
            Ok(vec![])
        }

        async fn send_message(
            &self,
            chat_id: i64,
            html: &str,
            keyboard: Option<InlineKeyboard>,
        ) -> Result<i64, TelegramError> {
            let mut id = self.next_msg_id.lock().unwrap();
            *id += 1;
            let msg_id = *id;
            self.sent
                .lock()
                .unwrap()
                .push((chat_id, html.to_string(), keyboard));
            Ok(msg_id)
        }

        async fn edit_message_reply_markup(
            &self,
            chat_id: i64,
            message_id: i64,
            keyboard: InlineKeyboard,
        ) -> Result<(), TelegramError> {
            self.edited_markup
                .lock()
                .unwrap()
                .push((chat_id, message_id, keyboard));
            Ok(())
        }

        async fn edit_message_text(
            &self,
            chat_id: i64,
            message_id: i64,
            html: &str,
            keyboard: Option<InlineKeyboard>,
        ) -> Result<(), TelegramError> {
            self.edited_text
                .lock()
                .unwrap()
                .push((chat_id, message_id, html.to_string(), keyboard));
            Ok(())
        }

        async fn answer_callback_query(
            &self,
            callback_id: &str,
            text: &str,
        ) -> Result<(), TelegramError> {
            self.answers
                .lock()
                .unwrap()
                .push((callback_id.to_string(), text.to_string()));
            Ok(())
        }

        async fn set_my_commands(&self, commands: &[BotCommand]) -> Result<(), TelegramError> {
            *self.commands.lock().unwrap() = commands.to_vec();
            Ok(())
        }
    }

    fn setup() -> (Store, FakeTelegram, BotHandler<FakeTelegram>) {
        let store = Store::open_in_memory().unwrap();
        let tg = FakeTelegram::default();
        let handler = BotHandler::new(store.clone(), tg.clone(), 12345, chrono_tz::Asia::Jakarta);
        (store, tg, handler)
    }

    fn seed_tx(store: &Store, key: &str, merchant: &str, amount: i64, ts: i64) -> TransactionRow {
        match store
            .insert_transaction(&NewTransaction {
                idempotency_key: key.into(),
                merchant: merchant.into(),
                amount_idr: amount,
                posted_at_millis: ts,
                local_date: "2026-12-24".into(),
            })
            .unwrap()
        {
            crate::db::InsertOutcome::Inserted(row) => row,
            crate::db::InsertOutcome::Duplicate(row) => row,
        }
    }

    #[tokio::test]
    async fn ignores_unauthorized_chat_and_advances_update_id() {
        let (store, tg, handler) = setup();
        seed_tx(&store, "k1", "ShopeePay", 496_522, 1000);

        handler
            .handle_update(Update {
                update_id: 10,
                message: Some(Message {
                    message_id: 1,
                    chat: Chat { id: 99999 },
                    text: Some("/total".into()),
                }),
                callback_query: None,
            })
            .await;

        handler
            .handle_update(Update {
                update_id: 11,
                message: None,
                callback_query: Some(CallbackQuery {
                    id: "cb1".into(),
                    message: Some(Message {
                        message_id: 2,
                        chat: Chat { id: 99999 },
                        text: None,
                    }),
                    data: Some("t:1".into()),
                }),
            })
            .await;

        assert!(tg.sent.lock().unwrap().is_empty());
        assert!(tg.edited_markup.lock().unwrap().is_empty());
        assert!(tg.answers.lock().unwrap().is_empty());
        assert_eq!(store.get_last_update_id().unwrap(), Some(11));
        assert_eq!(store.selected_summary().unwrap(), (0, 0));
    }

    #[tokio::test]
    async fn toggles_alert_button_and_answers_with_running_total() {
        let (store, tg, handler) = setup();
        let a = seed_tx(&store, "k1", "ShopeePay", 496_522, 2000);
        let b = seed_tx(&store, "k2", "DANA", 499_599, 1000);

        handler
            .handle_update(Update {
                update_id: 1,
                message: None,
                callback_query: Some(CallbackQuery {
                    id: "cb1".into(),
                    message: Some(Message {
                        message_id: 55,
                        chat: Chat { id: 12345 },
                        text: None,
                    }),
                    data: Some(format!("t:{}", a.id)),
                }),
            })
            .await;

        assert_eq!(store.selected_summary().unwrap(), (1, 496_522));
        assert_eq!(
            tg.edited_markup.lock().unwrap()[0].2[0][0].text,
            "✅ Selected"
        );
        assert!(tg.answers.lock().unwrap()[0].1.contains("Rp496.522"));

        handler
            .handle_update(Update {
                update_id: 2,
                message: None,
                callback_query: Some(CallbackQuery {
                    id: "cb2".into(),
                    message: Some(Message {
                        message_id: 56,
                        chat: Chat { id: 12345 },
                        text: None,
                    }),
                    data: Some(format!("t:{}", b.id)),
                }),
            })
            .await;
        assert_eq!(store.selected_summary().unwrap(), (2, 996_121));
        assert!(tg.answers.lock().unwrap()[1].1.contains("Rp996.121"));
    }

    #[tokio::test]
    async fn recent_clamps_limit_and_toggles_in_place() {
        let (store, tg, handler) = setup();
        for i in 1..=30 {
            seed_tx(&store, &format!("k{i}"), &format!("M{i}"), 10_000, 1000 + i);
        }

        handler
            .handle_update(Update {
                update_id: 1,
                message: Some(Message {
                    message_id: 1,
                    chat: Chat { id: 12345 },
                    text: Some("/recent 50".into()),
                }),
                callback_query: None,
            })
            .await;

        let sent = tg.sent.lock().unwrap();
        let kb = sent[0].2.as_ref().unwrap();
        assert_eq!(kb.len(), 26);
        let first_cb = kb[0][0].callback_data.clone().unwrap();
        assert!(first_cb.starts_with("r:"));
        drop(sent);

        handler
            .handle_update(Update {
                update_id: 2,
                message: None,
                callback_query: Some(CallbackQuery {
                    id: "cb_r".into(),
                    message: Some(Message {
                        message_id: 1,
                        chat: Chat { id: 12345 },
                        text: None,
                    }),
                    data: Some(first_cb),
                }),
            })
            .await;

        let edits = tg.edited_markup.lock().unwrap();
        assert_eq!(edits.len(), 1);
        assert!(edits[0].2[0][0].text.starts_with("✅ "));
        assert!(edits[0].2.last().unwrap()[0].text.contains("Rp10.000"));
    }

    #[tokio::test]
    async fn handles_total_sum_clear_and_retry_unnotified() {
        let (store, tg, handler) = setup();
        let a = seed_tx(&store, "k1", "ShopeePay", 496_522, 1000);
        store.toggle_selected(a.id).unwrap();

        handler
            .handle_update(Update {
                update_id: 1,
                message: Some(Message {
                    message_id: 1,
                    chat: Chat { id: 12345 },
                    text: Some("/sum".into()),
                }),
                callback_query: None,
            })
            .await;
        {
            let sent = tg.sent.lock().unwrap();
            assert!(sent[0].1.contains("<pre>"));
            assert!(sent[0].1.contains("Rp496.522"));
            let kb = sent[0].2.as_ref().unwrap();
            assert_eq!(
                kb[0][0].copy_text.as_ref().unwrap().text,
                "Rp496.522"
            );
            assert_eq!(
                kb[0][1].copy_text.as_ref().unwrap().text,
                "ShopeePay - Rp496.522\nTotal: Rp496.522"
            );
            assert_eq!(kb[1][0].callback_data.as_deref(), Some("clear"));
            assert_eq!(kb[1][1].callback_data.as_deref(), Some("ref"));
        }

        handler
            .handle_update(Update {
                update_id: 2,
                message: Some(Message {
                    message_id: 2,
                    chat: Chat { id: 12345 },
                    text: Some("/clear".into()),
                }),
                callback_query: None,
            })
            .await;
        assert_eq!(store.selected_summary().unwrap(), (0, 0));

        assert_eq!(store.list_unnotified(10).unwrap().len(), 1);
        handler.retry_unnotified().await;
        assert!(store.list_unnotified(10).unwrap().is_empty());
    }

    #[test]
    fn total_keyboard_omits_copy_list_when_over_256_units() {
        let items: Vec<TransactionRow> = (1..=3)
            .map(|i| TransactionRow {
                id: i,
                idempotency_key: format!("k{i}"),
                merchant: "M".repeat(100),
                amount_idr: 10_000,
                posted_at_millis: i * 1000,
                local_date: "2026-12-24".into(),
                selected: true,
                notified: true,
                telegram_message_id: Some(i),
            })
            .collect();
        let kb = BotHandler::<FakeTelegram>::total_keyboard(&items);
        assert_eq!(kb[0].len(), 1);
        assert_eq!(kb[0][0].copy_text.as_ref().unwrap().text, "Rp30.000");
        assert_eq!(kb[1].len(), 2);
    }

    #[tokio::test]
    async fn registers_expected_slash_commands() {
        let (_store, tg, handler) = setup();
        handler.register_commands().await;
        let names: Vec<String> = tg
            .commands
            .lock()
            .unwrap()
            .iter()
            .map(|c| c.command.clone())
            .collect();
        assert_eq!(names, vec!["recent", "total", "sum", "clear", "help"]);
    }

    #[tokio::test]
    async fn concurrent_notify_and_retry_sends_single_alert() {
        let store = Store::open_in_memory().unwrap();
        let row = seed_tx(&store, "k-race", "HoYoverse", 72_107, 1000);
        let calls = Arc::new(Mutex::new(0usize));

        #[derive(Clone)]
        struct SlowTelegram {
            calls: Arc<Mutex<usize>>,
        }

        #[async_trait::async_trait]
        impl TelegramClient for SlowTelegram {
            async fn get_updates(
                &self,
                _offset: Option<i64>,
                _timeout_secs: u64,
            ) -> Result<Vec<Update>, TelegramError> {
                Ok(vec![])
            }
            async fn send_message(
                &self,
                _chat_id: i64,
                _text: &str,
                _reply_markup: Option<InlineKeyboard>,
            ) -> Result<i64, TelegramError> {
                *self.calls.lock().unwrap() += 1;
                tokio::time::sleep(Duration::from_millis(40)).await;
                Ok(99)
            }
            async fn edit_message_text(
                &self,
                _chat_id: i64,
                _message_id: i64,
                _text: &str,
                _reply_markup: Option<InlineKeyboard>,
            ) -> Result<(), TelegramError> {
                Ok(())
            }
            async fn edit_message_reply_markup(
                &self,
                _chat_id: i64,
                _message_id: i64,
                _reply_markup: InlineKeyboard,
            ) -> Result<(), TelegramError> {
                Ok(())
            }
            async fn answer_callback_query(
                &self,
                _callback_query_id: &str,
                _text: &str,
            ) -> Result<(), TelegramError> {
                Ok(())
            }
        }

        let handler = BotHandler::new(
            store.clone(),
            SlowTelegram {
                calls: Arc::clone(&calls),
            },
            12345,
            chrono_tz::Asia::Jakarta,
        );
        let h1 = handler.clone();
        let h2 = handler.clone();
        let r1 = row.clone();
        let r2 = row.clone();

        let (res1, res2) = tokio::join!(
            h1.try_notify_transaction(&r1),
            h2.try_notify_transaction(&r2),
        );
        let sent_count = [res1.unwrap(), res2.unwrap()]
            .into_iter()
            .filter(|v| v.is_some())
            .count();
        assert_eq!(sent_count, 1);
        assert_eq!(*calls.lock().unwrap(), 1);
        assert!(store.list_unnotified(10).unwrap().is_empty());
    }
}
