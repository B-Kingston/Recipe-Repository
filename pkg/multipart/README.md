# multipart

Small `multipart/form-data` parser matching the three upload handlers
(`upload_thumbnail`, `add_note`, `transfer::import`) against multer 3.1.0 /
mime 0.3.17 over complete bodies (`pkg/http` always buffers the body).

## API

```blood
pub const INVALID_BOUNDARY_MESSAGE: str
pub const PHOTO_BODY_LIMIT: u64
pub const IMPORT_BODY_LIMIT: u64
pub fn boundary_of(content_type: view str) -> str fails { InvalidBoundary }

pub struct Cursor { .. }
pub fn Cursor.new(body: [u8], boundary: view str, limits: Limits) -> Cursor
pub fn Cursor.next_part(mut c: Cursor) -> Option<Part> fails { Error }
pub fn Cursor.data(mut c: Cursor) -> [u8] fails { Error }
pub fn Cursor.text(mut c: Cursor) -> str fails { Error }

pub struct Part { pub name: Option<str> }
pub struct Limits {
    pub max_body: u64 = 8_388_608
    pub max_parts: u64 = 64
    pub max_header_bytes: u64 = 16_384
    pub max_headers: u64 = 32
}
pub fn Limits.defaults() -> Limits
pub fn Limits.import() -> Limits
pub fn Limits.generous() -> Limits

// Error { place: Place, kind: ErrorKind }
// Place: Headers { part }, Data { part, name: Option<str> }, BetweenParts
// ErrorKind: BodyTooLarge, TooManyParts, HeadersTooLarge, TooManyHeaders,
//            Incomplete, BadHeader, BadBoundaryLine
```

`Cursor` is lazy and zero-copy: `next_part` parses through the next part's
headers without scanning its data; `data` returns that part's bytes as a view
into the complete body; stopping early never reads trailing bytes (so a
handler may break after `image` even if the tail is malformed). If the next
`next_part` is called with unread data, it drains that data first like
multer's `next_field`. `text` reads and decodes like `Field::text()`.

`boundary_of` ports `mime 0.3.17` parsing and `multer::parse_boundary`
acceptance/preservation (including empty, quoted spaces, 71+ byte and quoted
punctuation boundaries); every failure uses axum's exact plain-text refusal.

Field names are exactly multer's `ContentDispositionAttr::extract_from`: first
lowercase `name` at start or after ASCII whitespace/`;`, immediate `None` if
the following `=` is missing, quoted/unquoted rules, UTF-8 required, `\"`
replaced only when quoted had an escape. No percent decoding, no structured
recovery, no case folding. File names and `filename*` are not exposed.

Text decoding follows `encoding_rs` BOM sniffing (UTF-8, UTF-16LE, UTF-16BE),
UTF-8 replacement otherwise, and Windows-1252 for its WHATWG labels
(`iso-8859-1`, `latin1`, `us-ascii`, etc.) plus `utf-16le`/`utf-16be` labels.
No app client sends `Content-Type` charset on text fields; other recognised
legacy encodings fall back to UTF-8 rather than growing this spike.

Limits are only body bytes, part count, header bytes per part and header count.
Body limit is checked when the first `next_part` is called, matching a
complete body over axum's `DefaultBodyLimit` (all handlers report their
"could not be read" message).
