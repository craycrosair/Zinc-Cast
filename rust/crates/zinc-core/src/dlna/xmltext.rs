//! Text accumulation for `quick-xml` 0.41+, which reports character and entity references
//! (`&lt;`, `&#x7;`) as separate `Event::GeneralRef` events between `Event::Text` fragments.
//! Element text is the concatenation of all fragments. Taking only one fragment silently
//! truncates values such as escaped DIDL-Lite in `TrackMetaData`.
//!
//! Only the five predefined XML entities and numeric character references are resolved.
//! Any other entity is an error, because DTDs are refused and custom entities cannot be
//! legitimately declared.

use crate::error::{CoreError, Result};
use quick_xml::events::{BytesCData, BytesRef, BytesText};

/// Accumulates the text content of the current element.
#[derive(Debug, Default)]
pub(crate) struct TextBuf(String);

impl TextBuf {
    pub fn push_text(&mut self, t: &BytesText<'_>) -> Result<()> {
        let s = t
            .decode()
            .map_err(|e| CoreError::protocol(format!("bad XML text encoding: {e}")))?;
        self.0.push_str(&s);
        Ok(())
    }

    pub fn push_cdata(&mut self, c: &BytesCData<'_>) -> Result<()> {
        let s = c
            .decode()
            .map_err(|e| CoreError::protocol(format!("bad CDATA encoding: {e}")))?;
        self.0.push_str(&s);
        Ok(())
    }

    pub fn push_ref(&mut self, r: &BytesRef<'_>) -> Result<()> {
        if r.is_char_ref() {
            let c = r
                .resolve_char_ref()
                .map_err(|e| CoreError::protocol(format!("bad character reference: {e}")))?
                .ok_or_else(|| CoreError::protocol("bad character reference"))?;
            self.0.push(c);
            return Ok(());
        }
        let name = r
            .decode()
            .map_err(|e| CoreError::protocol(format!("bad entity reference: {e}")))?;
        let c = match name.as_ref() {
            "lt" => '<',
            "gt" => '>',
            "amp" => '&',
            "quot" => '"',
            "apos" => '\'',
            other => {
                return Err(CoreError::protocol(format!(
                    "undeclared entity '&{other};' refused"
                )));
            }
        };
        self.0.push(c);
        Ok(())
    }

    /// Takes the trimmed accumulated text, or `None` if it is blank.
    pub fn take(&mut self) -> Option<String> {
        let s = std::mem::take(&mut self.0);
        let t = s.trim();
        (!t.is_empty()).then(|| t.to_string())
    }
}
