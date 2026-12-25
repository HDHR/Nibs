use chrono::{DateTime, NaiveDate};
use chrono_tz::Tz;

use crate::db::TransactionRow;

pub fn format_idr(amount_idr: i64) -> String {
    let negative = amount_idr < 0;
    let digits = if amount_idr == i64::MIN {
        "9223372036854775808".to_string()
    } else {
        amount_idr.abs().to_string()
    };
    let mut grouped = String::with_capacity(digits.len() + digits.len() / 3);
    for (idx, ch) in digits.chars().enumerate() {
        if idx > 0 && (digits.len() - idx) % 3 == 0 {
            grouped.push('.');
        }
        grouped.push(ch);
    }
    if negative {
        format!("-Rp{grouped}")
    } else {
        format!("Rp{grouped}")
    }
}

pub fn escape_html(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            _ => out.push(ch),
        }
    }
    out
}

pub fn format_date_label(local_date: &str, today: NaiveDate) -> String {
    let Ok(date) = NaiveDate::parse_from_str(local_date, "%Y-%m-%d") else {
        return local_date.to_string();
    };
    if date == today {
        "Today".to_string()
    } else if date == today - chrono::Duration::days(1) {
        "Yesterday".to_string()
    } else {
        date.format("%d %b %Y").to_string()
    }
}

pub fn format_alert_html(merchant: &str, amount_idr: i64, posted_at_millis: i64, tz: Tz) -> String {
    let ts = DateTime::from_timestamp_millis(posted_at_millis)
        .map(|dt| dt.with_timezone(&tz).format("%d %b %Y · %H:%M").to_string())
        .unwrap_or_else(|| "Unknown time".to_string());
    format!(
        "✅ <b>{}</b>\n{}\n<i>{}</i>",
        escape_html(merchant),
        format_idr(amount_idr),
        ts
    )
}

pub fn format_recent_label(merchant: &str, amount_idr: i64, selected: bool) -> String {
    let box_icon = if selected { "✅" } else { "⬜" };
    format!("{box_icon} {merchant} · {}", format_idr(amount_idr))
}

pub fn format_total_plain(items: &[TransactionRow]) -> String {
    let total: i64 = items.iter().map(|r| r.amount_idr).fold(0i64, i64::saturating_add);
    let mut breakdown = String::new();
    for item in items {
        breakdown.push_str(&item.merchant);
        breakdown.push_str(" - ");
        breakdown.push_str(&format_idr(item.amount_idr));
        breakdown.push('\n');
    }
    breakdown.push_str("Total: ");
    breakdown.push_str(&format_idr(total));
    breakdown
}

pub fn format_total_html(items: &[TransactionRow]) -> String {
    if items.is_empty() {
        return "No transactions selected.".to_string();
    }
    let total: i64 = items.iter().map(|r| r.amount_idr).fold(0i64, i64::saturating_add);
    let mut breakdown = String::new();
    for item in items {
        breakdown.push_str(&escape_html(&item.merchant));
        breakdown.push_str(" - ");
        breakdown.push_str(&format_idr(item.amount_idr));
        breakdown.push('\n');
    }
    breakdown.push_str("Total: ");
    breakdown.push_str(&format_idr(total));

    format!(
        "<b>{} selected · <code>{}</code></b>\n\n<pre>{}</pre>",
        items.len(),
        format_idr(total),
        breakdown
    )
}

pub fn format_total_html_chunks(items: &[TransactionRow], max_chars: usize) -> Vec<String> {
    if items.is_empty() {
        return vec!["No transactions selected.".to_string()];
    }
    let single = format_total_html(items);
    if single.chars().count() <= max_chars {
        return vec![single];
    }

    let total: i64 = items.iter().map(|r| r.amount_idr).fold(0i64, i64::saturating_add);
    let total_line = format!("Total: {}", format_idr(total));
    let header = format!(
        "<b>{} selected · <code>{}</code></b>\n\n<pre>",
        items.len(),
        format_idr(total)
    );
    let cont_header = "<pre>";
    let footer = "</pre>";

    let mut chunks = Vec::new();
    let mut current_prefix = header.as_str();
    let mut body = String::new();

    for item in items {
        let mut line = escape_html(&item.merchant);
        line.push_str(" - ");
        line.push_str(&format_idr(item.amount_idr));
        line.push('\n');

        let candidate_len = current_prefix.chars().count()
            + body.chars().count()
            + line.chars().count()
            + footer.chars().count();
        if !body.is_empty() && candidate_len > max_chars {
            chunks.push(format!("{current_prefix}{body}{footer}"));
            current_prefix = cont_header;
            body.clear();
        }
        body.push_str(&line);
    }

    let with_total_len = current_prefix.chars().count()
        + body.chars().count()
        + total_line.chars().count()
        + footer.chars().count();
    if !body.is_empty() && with_total_len > max_chars {
        chunks.push(format!("{current_prefix}{body}{footer}"));
        chunks.push(format!("{cont_header}{total_line}{footer}"));
    } else {
        body.push_str(&total_line);
        chunks.push(format!("{current_prefix}{body}{footer}"));
    }

    chunks
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_idr_with_dot_grouping() {
        assert_eq!(format_idr(0), "Rp0");
        assert_eq!(format_idr(496_522), "Rp496.522");
        assert_eq!(format_idr(996_121), "Rp996.121");
        assert_eq!(format_idr(1_250_000_000), "Rp1.250.000.000");
        assert_eq!(format_idr(-50_000), "-Rp50.000");
    }

    #[test]
    fn escapes_html_special_characters() {
        assert_eq!(
            escape_html("<Shop & \"Co\">"),
            "&lt;Shop &amp; &quot;Co&quot;&gt;"
        );
    }

    #[test]
    fn formats_date_labels_relative_to_today() {
        let today = NaiveDate::from_ymd_opt(2026, 12, 24).unwrap();
        assert_eq!(format_date_label("2026-12-24", today), "Today");
        assert_eq!(format_date_label("2026-12-23", today), "Yesterday");
        assert_eq!(format_date_label("2026-12-22", today), "22 Dec 2026");
    }

    #[test]
    fn formats_alert_html_in_jakarta_timezone_with_escaping() {
        // 2026-12-24T08:30:00Z == 2026-12-24 15:30 WIB
        let ts = 1_798_101_000_000_i64;
        let msg = format_alert_html("A&B <Mart>", 496_522, ts, chrono_tz::Asia::Jakarta);
        assert!(msg.contains("A&amp;B &lt;Mart&gt;"));
        assert!(msg.contains("Rp496.522"));
        assert!(msg.contains("24 Dec 2026 · 15:30"));
    }

    #[test]
    fn formats_total_html_breakdown_with_pre_block() {
        let items = vec![
            TransactionRow {
                id: 1,
                idempotency_key: "k1".into(),
                merchant: "ShopeePay & Co".into(),
                amount_idr: 496_522,
                posted_at_millis: 2000,
                local_date: "2026-12-24".into(),
                selected: true,
                notified: true,
                telegram_message_id: Some(10),
            },
            TransactionRow {
                id: 2,
                idempotency_key: "k2".into(),
                merchant: "DANA".into(),
                amount_idr: 499_599,
                posted_at_millis: 1000,
                local_date: "2026-12-24".into(),
                selected: true,
                notified: true,
                telegram_message_id: Some(11),
            },
        ];
        let html = format_total_html(&items);
        assert!(html.contains("2 selected"));
        assert!(html.contains("Rp996.121"));
        assert!(html.contains("<pre>"));
        assert!(html.contains("ShopeePay &amp; Co - Rp496.522\nDANA - Rp499.599\nTotal: Rp996.121"));
        assert!(html.contains("</pre>"));
    }

    #[test]
    fn formats_recent_button_label_with_checkmark() {
        assert_eq!(
            format_recent_label("ShopeePay", 496_522, false),
            "⬜ ShopeePay · Rp496.522"
        );
        assert_eq!(
            format_recent_label("DANA", 499_599, true),
            "✅ DANA · Rp499.599"
        );
    }

    #[test]
    fn formats_total_html_chunks_under_limit() {
        let items: Vec<TransactionRow> = (1..=40)
            .map(|i| TransactionRow {
                id: i,
                idempotency_key: format!("k{i}"),
                merchant: format!("Merchant-{i:02}-{}", "X".repeat(160)),
                amount_idr: 10_000,
                posted_at_millis: i * 1000,
                local_date: "2026-12-24".into(),
                selected: true,
                notified: true,
                telegram_message_id: Some(i),
            })
            .collect();

        let chunks = format_total_html_chunks(&items, 4096);
        assert!(chunks.len() > 1, "expected multiple chunks, got {}", chunks.len());
        for chunk in &chunks {
            assert!(
                chunk.chars().count() <= 4096,
                "chunk exceeded 4096 chars: {}",
                chunk.chars().count()
            );
            assert!(chunk.contains("<pre>") && chunk.contains("</pre>"));
        }
        assert!(chunks[0].contains("40 selected"));
        assert!(chunks.last().unwrap().contains("Total: Rp400.000"));
        for i in 1..=40 {
            let needle = format!("Merchant-{i:02}-");
            assert!(chunks.iter().any(|c| c.contains(&needle)), "missing {needle}");
        }
    }
}
