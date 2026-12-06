use chrono::{DateTime, Datelike, Timelike, Utc};
use serde::Serialize;

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalTime {
    year: i32,
    month: u32,
    day: u32,
    hour: u32,
    minute: u32,
    second: u32,
    weekday: u32,
    offset_minutes: i32,
    timezone: String,
    timestamp: i64,
}

pub fn local_time() -> LocalTime {
    local_time_at(Utc::now().timestamp()).expect("current timestamp fits calendar range")
}

pub fn local_time_at(timestamp: i64) -> Result<LocalTime, String> {
    let (offset, _, timezone) = zone_at(timestamp);
    let local = DateTime::from_timestamp(
        timestamp
            .checked_add(i64::from(offset))
            .ok_or("timestamp overflow")?,
        0,
    )
    .ok_or("timestamp outside calendar range")?;
    Ok(LocalTime {
        year: local.year(),
        month: local.month(),
        day: local.day(),
        hour: local.hour(),
        minute: local.minute(),
        second: local.second(),
        weekday: local.weekday().num_days_from_sunday(),
        offset_minutes: -(offset / 60),
        timezone,
        timestamp,
    })
}

pub(crate) fn zone_at(_timestamp: i64) -> (i32, String, String) {
    (0, "UTC".into(), "UTC".into())
}
