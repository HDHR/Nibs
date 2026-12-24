use std::path::Path;
use std::sync::{Arc, Mutex};

use rusqlite::{params, Connection, OptionalExtension, Row};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransactionRow {
    pub id: i64,
    pub idempotency_key: String,
    pub merchant: String,
    pub amount_idr: i64,
    pub posted_at_millis: i64,
    pub local_date: String,
    pub selected: bool,
    pub notified: bool,
    pub telegram_message_id: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NewTransaction {
    pub idempotency_key: String,
    pub merchant: String,
    pub amount_idr: i64,
    pub posted_at_millis: i64,
    pub local_date: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum InsertOutcome {
    Inserted(TransactionRow),
    Duplicate(TransactionRow),
}

#[derive(Clone)]
pub struct Store {
    conn: Arc<Mutex<Connection>>,
}

impl Store {
    pub fn open(path: &Path) -> Result<Self, String> {
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                std::fs::create_dir_all(parent)
                    .map_err(|e| format!("failed to create database dir: {e}"))?;
            }
        }
        let conn = Connection::open(path).map_err(|e| format!("failed to open sqlite db: {e}"))?;
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA foreign_keys = ON;
             PRAGMA busy_timeout = 5000;",
        )
        .map_err(|e| format!("failed to configure sqlite pragmas: {e}"))?;
        Self::init(conn)
    }

    pub fn open_in_memory() -> Result<Self, String> {
        let conn = Connection::open_in_memory()
            .map_err(|e| format!("failed to open in-memory sqlite db: {e}"))?;
        conn.execute_batch("PRAGMA foreign_keys = ON;")
            .map_err(|e| format!("failed to configure sqlite pragmas: {e}"))?;
        Self::init(conn)
    }

    fn init(conn: Connection) -> Result<Self, String> {
        conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS transactions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                idempotency_key TEXT NOT NULL UNIQUE,
                merchant TEXT NOT NULL,
                amount_idr INTEGER NOT NULL,
                posted_at_millis INTEGER NOT NULL,
                local_date TEXT NOT NULL,
                selected INTEGER NOT NULL DEFAULT 0,
                notified INTEGER NOT NULL DEFAULT 0,
                telegram_message_id INTEGER
            );
            CREATE INDEX IF NOT EXISTS idx_transactions_date_time
                ON transactions (local_date DESC, posted_at_millis DESC, id DESC);
            CREATE TABLE IF NOT EXISTS bot_state (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );",
        )
        .map_err(|e| format!("failed to initialize sqlite schema: {e}"))?;
        Ok(Self {
            conn: Arc::new(Mutex::new(conn)),
        })
    }

    pub fn insert_transaction(&self, tx: &NewTransaction) -> Result<InsertOutcome, String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        let changed = conn
            .execute(
                "INSERT OR IGNORE INTO transactions
                 (idempotency_key, merchant, amount_idr, posted_at_millis, local_date)
                 VALUES (?1, ?2, ?3, ?4, ?5)",
                params![
                    tx.idempotency_key,
                    tx.merchant,
                    tx.amount_idr,
                    tx.posted_at_millis,
                    tx.local_date
                ],
            )
            .map_err(|e| format!("failed to insert transaction: {e}"))?;

        let row = conn
            .query_row(
                "SELECT id, idempotency_key, merchant, amount_idr, posted_at_millis,
                        local_date, selected, notified, telegram_message_id
                 FROM transactions
                 WHERE idempotency_key = ?1",
                params![tx.idempotency_key],
                map_transaction_row,
            )
            .map_err(|e| format!("failed to fetch transaction: {e}"))?;

        if changed > 0 {
            Ok(InsertOutcome::Inserted(row))
        } else {
            Ok(InsertOutcome::Duplicate(row))
        }
    }

    pub fn mark_notified(&self, id: i64, telegram_message_id: Option<i64>) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        conn.execute(
            "UPDATE transactions SET notified = 1, telegram_message_id = ?2 WHERE id = ?1",
            params![id, telegram_message_id],
        )
        .map_err(|e| format!("failed to mark notified: {e}"))?;
        Ok(())
    }

    pub fn list_unnotified(&self, limit: usize) -> Result<Vec<TransactionRow>, String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT id, idempotency_key, merchant, amount_idr, posted_at_millis,
                        local_date, selected, notified, telegram_message_id
                 FROM transactions
                 WHERE notified = 0
                 ORDER BY posted_at_millis ASC, id ASC
                 LIMIT ?1",
            )
            .map_err(|e| format!("failed to prepare unnotified query: {e}"))?;
        let rows = stmt
            .query_map(params![limit as i64], map_transaction_row)
            .map_err(|e| format!("failed to query unnotified: {e}"))?
            .collect::<Result<Vec<_>, _>>()
            .map_err(|e| format!("failed to read unnotified row: {e}"))?;
        Ok(rows)
    }

    pub fn is_notified(&self, id: i64) -> Result<bool, String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        let notified: Option<i64> = conn
            .query_row(
                "SELECT notified FROM transactions WHERE id = ?1",
                params![id],
                |row| row.get(0),
            )
            .optional()
            .map_err(|e| format!("failed to check notified status: {e}"))?;
        Ok(notified == Some(1))
    }

    pub fn toggle_selected(&self, id: i64) -> Result<Option<TransactionRow>, String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        let changed = conn
            .execute(
                "UPDATE transactions SET selected = CASE WHEN selected = 0 THEN 1 ELSE 0 END WHERE id = ?1",
                params![id],
            )
            .map_err(|e| format!("failed to toggle selection: {e}"))?;
        if changed == 0 {
            return Ok(None);
        }
        conn.query_row(
            "SELECT id, idempotency_key, merchant, amount_idr, posted_at_millis,
                    local_date, selected, notified, telegram_message_id
             FROM transactions WHERE id = ?1",
            params![id],
            map_transaction_row,
        )
        .optional()
        .map_err(|e| format!("failed to read toggled row: {e}"))
    }

    pub fn list_recent(&self, limit: usize) -> Result<Vec<TransactionRow>, String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT id, idempotency_key, merchant, amount_idr, posted_at_millis,
                        local_date, selected, notified, telegram_message_id
                 FROM transactions
                 ORDER BY local_date DESC, posted_at_millis DESC, id DESC
                 LIMIT ?1",
            )
            .map_err(|e| format!("failed to prepare recent query: {e}"))?;
        let rows = stmt
            .query_map(params![limit as i64], map_transaction_row)
            .map_err(|e| format!("failed to query recent: {e}"))?
            .collect::<Result<Vec<_>, _>>()
            .map_err(|e| format!("failed to read recent row: {e}"))?;
        Ok(rows)
    }

    pub fn list_selected(&self) -> Result<Vec<TransactionRow>, String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        let mut stmt = conn
            .prepare(
                "SELECT id, idempotency_key, merchant, amount_idr, posted_at_millis,
                        local_date, selected, notified, telegram_message_id
                 FROM transactions
                 WHERE selected = 1
                 ORDER BY local_date DESC, posted_at_millis DESC, id DESC",
            )
            .map_err(|e| format!("failed to prepare selected query: {e}"))?;
        let rows = stmt
            .query_map([], map_transaction_row)
            .map_err(|e| format!("failed to query selected: {e}"))?
            .collect::<Result<Vec<_>, _>>()
            .map_err(|e| format!("failed to read selected row: {e}"))?;
        Ok(rows)
    }

    pub fn selected_summary(&self) -> Result<(usize, i64), String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        let (count, total): (i64, i64) = conn
            .query_row(
                "SELECT COUNT(*), COALESCE(SUM(amount_idr), 0) FROM transactions WHERE selected = 1",
                [],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .map_err(|e| format!("failed to compute selected summary: {e}"))?;
        Ok((count.max(0) as usize, total))
    }

    pub fn clear_selection(&self) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        conn.execute("UPDATE transactions SET selected = 0 WHERE selected != 0", [])
            .map_err(|e| format!("failed to clear selection: {e}"))?;
        Ok(())
    }

    pub fn get_last_update_id(&self) -> Result<Option<i64>, String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        let raw: Option<String> = conn
            .query_row(
                "SELECT value FROM bot_state WHERE key = 'last_update_id'",
                [],
                |row| row.get(0),
            )
            .optional()
            .map_err(|e| format!("failed to read last_update_id: {e}"))?;
        Ok(raw.and_then(|s| s.parse::<i64>().ok()))
    }

    pub fn set_last_update_id(&self, update_id: i64) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "db lock poisoned".to_string())?;
        conn.execute(
            "INSERT INTO bot_state (key, value) VALUES ('last_update_id', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![update_id.to_string()],
        )
        .map_err(|e| format!("failed to write last_update_id: {e}"))?;
        Ok(())
    }
}

fn map_transaction_row(row: &Row<'_>) -> rusqlite::Result<TransactionRow> {
    Ok(TransactionRow {
        id: row.get(0)?,
        idempotency_key: row.get(1)?,
        merchant: row.get(2)?,
        amount_idr: row.get(3)?,
        posted_at_millis: row.get(4)?,
        local_date: row.get(5)?,
        selected: row.get::<_, i64>(6)? != 0,
        notified: row.get::<_, i64>(7)? != 0,
        telegram_message_id: row.get(8)?,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample(key: &str, merchant: &str, amount: i64, ts: i64, date: &str) -> NewTransaction {
        NewTransaction {
            idempotency_key: key.into(),
            merchant: merchant.into(),
            amount_idr: amount,
            posted_at_millis: ts,
            local_date: date.into(),
        }
    }

    #[test]
    fn inserts_idempotently_and_returns_duplicate_on_same_key() {
        let store = Store::open_in_memory().unwrap();
        let tx = sample("k1", "ShopeePay", 496_522, 1000, "2026-12-24");

        let first = store.insert_transaction(&tx).unwrap();
        let second = store.insert_transaction(&tx).unwrap();

        match (first, second) {
            (InsertOutcome::Inserted(a), InsertOutcome::Duplicate(b)) => {
                assert_eq!(a.id, b.id);
                assert_eq!(a.merchant, "ShopeePay");
                assert!(!a.selected);
                assert!(!a.notified);
            }
            other => panic!("unexpected outcomes: {other:?}"),
        }
    }

    #[test]
    fn toggles_selection_summarizes_and_clears() {
        let store = Store::open_in_memory().unwrap();
        let InsertOutcome::Inserted(a) = store
            .insert_transaction(&sample("k1", "ShopeePay", 496_522, 2000, "2026-12-24"))
            .unwrap()
        else {
            panic!("expected insert");
        };
        let InsertOutcome::Inserted(b) = store
            .insert_transaction(&sample("k2", "DANA", 499_599, 1000, "2026-12-23"))
            .unwrap()
        else {
            panic!("expected insert");
        };

        assert_eq!(store.selected_summary().unwrap(), (0, 0));
        assert!(store.toggle_selected(a.id).unwrap().unwrap().selected);
        assert!(store.toggle_selected(b.id).unwrap().unwrap().selected);
        assert_eq!(store.selected_summary().unwrap(), (2, 996_121));

        let selected = store.list_selected().unwrap();
        assert_eq!(selected.iter().map(|r| r.id).collect::<Vec<_>>(), vec![a.id, b.id]);

        assert!(!store.toggle_selected(a.id).unwrap().unwrap().selected);
        assert_eq!(store.selected_summary().unwrap(), (1, 499_599));

        store.clear_selection().unwrap();
        assert_eq!(store.selected_summary().unwrap(), (0, 0));
    }

    #[test]
    fn lists_recent_newest_first_and_tracks_notified_and_update_id() {
        let store = Store::open_in_memory().unwrap();
        for i in 1..=5 {
            store
                .insert_transaction(&sample(
                    &format!("k{i}"),
                    &format!("M{i}"),
                    10_000 * i,
                    1000 + i,
                    "2026-12-24",
                ))
                .unwrap();
        }

        let recent = store.list_recent(3).unwrap();
        assert_eq!(
            recent.iter().map(|r| r.merchant.as_str()).collect::<Vec<_>>(),
            vec!["M5", "M4", "M3"]
        );

        let pending = store.list_unnotified(10).unwrap();
        assert_eq!(pending.len(), 5);
        store.mark_notified(pending[0].id, Some(77)).unwrap();
        assert_eq!(store.list_unnotified(10).unwrap().len(), 4);

        assert_eq!(store.get_last_update_id().unwrap(), None);
        store.set_last_update_id(42).unwrap();
        assert_eq!(store.get_last_update_id().unwrap(), Some(42));
        store.set_last_update_id(99).unwrap();
        assert_eq!(store.get_last_update_id().unwrap(), Some(99));
    }
}
