//! Error surface shared by every exported function.
//!
//! Error messages never carry a stack trace or internal path (0.4 GÜVENLİK
//! PROTOKOLÜ): they name the offending field and nothing else.

#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum CoreError {
    #[error("invalid date `{0}`, expected YYYY-MM-DD")]
    InvalidDate(String),

    #[error("invalid value for `{field}`: {reason}")]
    InvalidValue { field: String, reason: String },

    #[error("inconsistent ledger: {0}")]
    Inconsistent(String),

    #[error("not found: {0}")]
    NotFound(String),
}

pub type CoreResult<T> = Result<T, CoreError>;

pub(crate) fn parse_date(s: &str) -> CoreResult<chrono::NaiveDate> {
    chrono::NaiveDate::parse_from_str(s, "%Y-%m-%d")
        .map_err(|_| CoreError::InvalidDate(s.to_string()))
}

pub(crate) fn fmt_date(d: chrono::NaiveDate) -> String {
    d.format("%Y-%m-%d").to_string()
}
