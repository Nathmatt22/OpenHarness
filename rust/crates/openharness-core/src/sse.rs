//! SSE parsing for the two provider wire formats.
//!
//! The parser is incremental: network chunks split frames anywhere, so bytes
//! are buffered until a blank line closes the frame.

/// One `event:` / `data:` frame.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SseFrame {
    pub event: String,
    pub data: String,
}

/// Incremental server-sent-events parser.
#[derive(Debug, Default)]
pub struct SseParser {
    buffer: String,
}

impl SseParser {
    /// Feed one decoded chunk and return every frame it completed.
    pub fn push(&mut self, chunk: &str) -> Vec<SseFrame> {
        self.buffer.push_str(chunk);
        let mut frames = Vec::new();
        while let Some((index, length)) = find_separator(&self.buffer) {
            let block: String = self.buffer[..index].to_string();
            self.buffer.drain(..index + length);
            if let Some(frame) = parse_block(&block) {
                frames.push(frame);
            }
        }
        frames
    }

    /// Flush a trailing frame that was not followed by a blank line.
    pub fn finish(&mut self) -> Option<SseFrame> {
        let block = std::mem::take(&mut self.buffer);
        parse_block(&block)
    }
}

/// Position and length of the first frame separator.
fn find_separator(buffer: &str) -> Option<(usize, usize)> {
    let crlf = buffer.find("\r\n\r\n").map(|index| (index, 4));
    let lf = buffer.find("\n\n").map(|index| (index, 2));
    match (crlf, lf) {
        (Some(left), Some(right)) => Some(if left.0 <= right.0 { left } else { right }),
        (Some(only), None) => Some(only),
        (None, Some(only)) => Some(only),
        (None, None) => None,
    }
}

fn parse_block(block: &str) -> Option<SseFrame> {
    if block.trim().is_empty() {
        return None;
    }
    let mut event = String::new();
    let mut data_lines: Vec<&str> = Vec::new();
    for line in block.split('\n') {
        let line = line.strip_suffix('\r').unwrap_or(line);
        if let Some(rest) = line.strip_prefix("event:") {
            event = rest.trim().to_string();
        } else if let Some(rest) = line.strip_prefix("data:") {
            data_lines.push(rest.trim());
        }
    }
    if data_lines.is_empty() {
        return None;
    }
    Some(SseFrame { event, data: data_lines.join("\n") })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_two_frames_from_one_chunk() {
        let mut parser = SseParser::default();
        let frames = parser.push("event: a\ndata: one\n\ndata: two\n\n");
        assert_eq!(frames.len(), 2);
        assert_eq!(frames[0], SseFrame { event: "a".into(), data: "one".into() });
        assert_eq!(frames[1], SseFrame { event: String::new(), data: "two".into() });
    }

    #[test]
    fn joins_multi_line_data() {
        let mut parser = SseParser::default();
        let frames = parser.push("data: line1\ndata: line2\n\n");
        assert_eq!(frames[0].data, "line1\nline2");
    }

    #[test]
    fn waits_for_the_separator_across_chunks() {
        let mut parser = SseParser::default();
        assert!(parser.push("data: par").is_empty());
        assert!(parser.push("tial").is_empty());
        let frames = parser.push("\n\n");
        assert_eq!(frames.len(), 1);
        assert_eq!(frames[0].data, "partial");
    }

    #[test]
    fn handles_crlf_separators() {
        let mut parser = SseParser::default();
        let frames = parser.push("data: x\r\n\r\n");
        assert_eq!(frames[0].data, "x");
    }

    #[test]
    fn ignores_comment_blocks() {
        let mut parser = SseParser::default();
        assert!(parser.push(": keep-alive\n\n").is_empty());
    }

    #[test]
    fn finish_flushes_unterminated_frame() {
        let mut parser = SseParser::default();
        parser.push("data: last");
        assert_eq!(parser.finish().map(|frame| frame.data), Some("last".to_string()));
        assert!(parser.finish().is_none());
    }
}
