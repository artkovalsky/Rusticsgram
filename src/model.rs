use serde_json::{json, Value as V};
use std::collections::BTreeMap;

#[cfg(test)]
#[path = "narrow_model_tests.rs"]
mod narrow_model_tests;

pub const WINDOW: usize = 96;
pub const CHAT_LIMIT: usize = 512;

pub fn s(v: &V) -> &str {
    v.as_str().unwrap_or_default()
}
pub fn ty(v: &V) -> &str {
    s(&v["@type"])
}
pub fn n(v: &V) -> i64 {
    v.as_i64().or_else(|| s(v).parse().ok()).unwrap_or_default()
}
pub fn array(v: &V) -> &[V] {
    v.as_array().map(Vec::as_slice).unwrap_or_default()
}
pub fn clip(value: &str, count: usize) -> String {
    if let Some((i, _)) = value.char_indices().nth(count) {
        format!("{}…", &value[..i])
    } else {
        value.to_owned()
    }
}

pub fn main_order(positions: &V) -> i64 {
    array(positions)
        .iter()
        .find(|p| ty(&p["list"]) == "chatListMain")
        .map_or(0, |p| n(&p["order"]))
}

pub fn chat_list_key(list: &V) -> Option<i64> {
    match ty(list) {
        "chatListMain" => Some(0),
        "chatListArchive" => Some(-1),
        "chatListFolder" if n(&list["chat_folder_id"]) > 0 => Some(n(&list["chat_folder_id"])),
        _ => None,
    }
}

pub fn photo(photo: &V) -> &V {
    // Prefer a display-sized image even when Telegram offers the camera original.
    let sizes = array(&photo["sizes"]);
    sizes
        .iter()
        .min_by_key(|p| {
            let span = n(&p["width"]).max(n(&p["height"]));
            if span <= 1280 {
                1280 - span
            } else {
                span
            }
        })
        .map(|p| &p["photo"])
        .unwrap_or(&V::Null)
}

pub fn file_info(kind: &str, file: &V) -> V {
    let size = n(&file["size"]).max(n(&file["expected_size"]));
    let mut info = json!({"kind":kind,"file":n(&file["id"]),"size":size});
    let local = &file["local"];
    if n(&file["size"]) <= 0
        || local["can_be_downloaded"] == false
        || local["is_downloading_active"] == true
        || local["is_downloading_completed"] == true
    {
        info["manualOnly"] = json!(true);
    }
    info
}

fn audio_metadata(audio: &V) -> (String, String) {
    let field = |key| clip(s(&audio[key]).trim(), 128).replace(['\n', '\r'], " ");
    let mut title = field("title");
    if title.is_empty() {
        title = field("file_name");
    }
    (title, field("performer"))
}

pub fn media(c: &V) -> V {
    let sticker = if ty(c) == "messageAnimatedEmoji" {
        &c["animated_emoji"]["sticker"]
    } else {
        &c["sticker"]
    };
    match ty(c) {
        "messagePhoto" | "storyContentPhoto" => file_info("photo", photo(&c["photo"])),
        "messageDocument" => {
            let mut info = file_info("document", &c["document"]["document"]);
            info["name"] = json!(clip(s(&c["document"]["file_name"]), 128));
            info
        }
        "messageVoiceNote" => file_info("voice", &c["voice_note"]["voice"]),
        "messageAnimation" => {
            let animation = &c["animation"];
            let mime = s(&animation["mime_type"]).to_ascii_lowercase();
            let kind = match mime.as_str() {
                "image/gif" => "gif",
                "video/mp4" => "gifVideo",
                "" | "application/octet-stream" => {
                    let name = s(&animation["file_name"]).to_ascii_lowercase();
                    if name.ends_with(".gif") {
                        "gif"
                    } else if name.ends_with(".mp4") {
                        "gifVideo"
                    } else {
                        return V::Null;
                    }
                }
                _ => return V::Null,
            };
            file_info(kind, &animation["animation"])
        }
        "messageAudio" => {
            let audio = &c["audio"];
            let mut info = file_info("audio", &audio["audio"]);
            let (title, performer) = audio_metadata(audio);
            info["title"] = json!(title);
            info["performer"] = json!(performer);
            info
        }
        "messageVideoNote" => file_info("videoNote", &c["video_note"]["video"]),
        "storyContentVideo" | "messageVideo" => file_info("video", &c["video"]["video"]),
        "messageSticker" | "messageAnimatedEmoji" => {
            let format = ty(&sticker["format"]);
            let kind = match format {
                "stickerFormatTgs" => "tgs",
                "stickerFormatWebp" => "webp",
                "stickerFormatWebm" => "webm",
                _ => return V::Null,
            };
            let mut info = file_info(kind, &sticker["sticker"]);
            info["animatedEmoji"] = json!(ty(c) == "messageAnimatedEmoji");
            info["emoji"] = json!(clip(s(&sticker["emoji"]), 32));
            let thumb = &sticker["thumbnail"];
            let usable = |file: &V| {
                n(&file["id"]) > 0 && n(&file["size"]).max(n(&file["expected_size"])) <= 262144
            };
            let (file, preview_format) = if matches!(
                ty(&thumb["format"]),
                "thumbnailFormatWebp" | "thumbnailFormatJpeg" | "thumbnailFormatPng"
            ) && usable(&thumb["file"])
            {
                (&thumb["file"], "image")
            } else {
                (&sticker["sticker"], format)
            };
            if usable(file) {
                info["preview"] = json!({"file":n(&file["id"]), "format":preview_format});
            }
            if ty(c) == "messageSticker"
                && matches!(kind, "tgs" | "webm")
                && n(&info["file"]) > 0
                && (1..=262144).contains(&n(&info["size"]))
            {
                info["motion"] = json!({"file":info["file"],"format":format});
            }
            info
        }
        _ => V::Null,
    }
}

pub fn sticker_preview(row: &V, file: i64) -> Option<&V> {
    if file <= 0 || row["ephemeral"] == true || row["timed"] == true || row["spoiler"] == true {
        return None;
    }
    let media = &row["media"];
    [&media["motion"], &media["preview"]]
        .into_iter()
        .find(|p| p["file"] == file)
}

pub fn description(c: &V) -> String {
    display_text(c).0
}

// Keep the byte offset of the author's text in the displayed string. A generated
// label (including a file name) can itself contain a newline.
fn display_text(c: &V) -> (String, Option<usize>) {
    let label = match ty(c) {
        "messageText" => return (clip(s(&c["text"]["text"]), 8192), Some(0)),
        "messageAnimatedEmoji" => return (clip(s(&c["emoji"]), 32), Some(0)),
        "messagePhoto" => "Фото".into(),
        "messageVideo" => "Видео".into(),
        "messageAnimation" => "GIF".into(),
        "messageVideoNote" => "Видеосообщение".into(),
        "messageVoiceNote" => format!("Голосовое · {} с", n(&c["voice_note"]["duration"])),
        "messageSticker" => format!("{} Стикер", s(&c["sticker"]["emoji"])),
        "messageDocument" => format!("Файл · {}", s(&c["document"]["file_name"])),
        "messageAudio" => {
            let (title, performer) = audio_metadata(&c["audio"]);
            match (title.is_empty(), performer.is_empty()) {
                (true, true) => "Аудио".into(),
                (true, false) => format!("Аудио · {performer}"),
                (false, true) => format!("Аудио · {title}"),
                (false, false) => format!("Аудио · {performer} — {title}"),
            }
        }
        "messagePoll" => format!("Опрос · {}", s(&c["poll"]["question"]["text"])),
        "messageCall" => "Звонок".into(),
        "messageContact" => "Контакт".into(),
        "messageLocation" => "Геопозиция".into(),
        "messagePinMessage" => "Закреплено сообщение".into(),
        "messageChatSetMessageAutoDeleteTime" => "Изменён таймер удаления".into(),
        "messageExpiredPhoto"
        | "messageExpiredVideo"
        | "messageExpiredVoiceNote"
        | "messageExpiredVideoNote" => "Срок просмотра истёк".into(),
        "" => return (String::new(), None),
        _ => "Сообщение другого типа".into(),
    };
    let caption = s(&c["caption"]["text"]);
    if caption.is_empty() {
        (label, None)
    } else {
        let start = label.len() + 1;
        (format!("{}\n{}", label, clip(caption, 4096)), Some(start))
    }
}

pub(crate) fn has_spoiler(formatted: &V) -> bool {
    array(&formatted["entities"])
        .iter()
        .any(|e| ty(&e["type"]) == "textEntityTypeSpoiler")
}

pub fn preview(m: &V) -> String {
    if !m["self_destruct_type"].is_null()
        || !m["ephemeral_content"].is_null()
        || m["content"]["is_secret"] == true
    {
        return "Исчезающее сообщение".into();
    }
    let content = &m["content"];
    if has_spoiler(&content["text"])
        || has_spoiler(&content["caption"])
        || has_spoiler(&content["poll"]["question"])
        || content["has_spoiler"] == true
    {
        return "Спойлер".into();
    }
    clip(&description(&m["content"]), 100).replace(['\n', '\r'], " ")
}

// A group may prohibit text while allowing individual attachment types.
pub fn media_only_permissions(chat: &V, permissions: &V) -> V {
    if permissions["can_send_basic_messages"] != false
        || chat["channel"] == true
        || n(&chat["secret"]) != 0
        || n(&chat["user"]) != 0
    {
        return V::Null;
    }
    let mut allowed = V::Null;
    for (kind, flag) in [
        ("photo", "can_send_photos"),
        ("video", "can_send_videos"),
        ("poll", "can_send_polls"),
        ("file", "can_send_documents"),
        ("voice", "can_send_voice_notes"),
        ("videoNote", "can_send_video_notes"),
    ] {
        if permissions[flag] == true {
            allowed[kind] = json!(true);
        }
    }
    allowed
}

// Store only explicit media restrictions in chat rows. Text uses the existing write flag.
pub fn denied_media(permissions: &V) -> V {
    let mut denied = Vec::new();
    if let Some(fields) = permissions.as_object() {
        for (key, value) in fields {
            if value == false && key.starts_with("can_send_") && key != "can_send_basic_messages" {
                denied.push(key);
            }
        }
    }
    json!(denied)
}

pub fn chat(c: &V) -> V {
    let t = &c["type"];
    let secret = ty(t) == "chatTypeSecret";
    let last = &c["last_message"];
    let mut row = json!({
        "avatar": s(&c["photo"]["minithumbnail"]["data"]),
        "avatarFile": n(&c["photo"]["small"]["id"]),
        "outbox": n(&c["last_read_outbox_message_id"]),
        "readInbox": n(&c["last_read_inbox_message_id"]), "last": n(&last["id"]),
        "id": n(&c["id"]), "title": clip(s(&c["title"]), 128),
        "user": n(&t["user_id"]), "secret": n(&t["secret_chat_id"]), "supergroup": n(&t["supergroup_id"]),
        "basicGroup": n(&t["basic_group_id"]),
        "timer": n(&c["message_auto_delete_time"]),
        "protected": c["has_protected_content"] == true,
        "replyMarkupMessage": n(&c["reply_markup_message_id"]),
        "channel": t["is_channel"] == true, "unread": n(&c["unread_count"]),
        "order": main_order(&c["positions"]), "positions": c["positions"], "date": n(&last["date"]),
        "text": if secret { "Секретный чат".into() } else { preview(last) },
        "write": c["permissions"]["can_send_basic_messages"] != false && t["is_channel"] != true
    });
    let allowed = media_only_permissions(&row, &c["permissions"]);
    if n(&row["user"]) == 0 && row["channel"] != true {
        row["deniedMedia"] = denied_media(&c["permissions"]);
    }
    if !allowed.is_null() {
        row["mediaOnly"] = allowed;
    }
    row
}

// TDLib entity offsets and Android spans both use UTF-16 code units. Keep the
// visible part of an entity when its end falls beyond the display limit.
fn display_entities(formatted: &V, visible: &str, prefix: usize) -> V {
    let source = s(&formatted["text"]);
    let visible_len = visible.encode_utf16().count();
    let source_len = source.encode_utf16().count();
    let limit = if visible != source && visible.ends_with('…') {
        visible_len.saturating_sub(1)
    } else {
        visible_len
    };
    json!(array(&formatted["entities"])
        .iter()
        .filter_map(|e| {
            let start = usize::try_from(e["offset"].as_u64()?).ok()?;
            let len = usize::try_from(e["length"].as_u64()?).ok()?;
            let end = start.checked_add(len)?;
            if len == 0 || start >= limit || start >= source_len {
                return None;
            }
            if end > limit.min(source_len)
                && matches!(
                    ty(&e["type"]),
                    "textEntityTypeUrl" | "textEntityTypeTextUrl" | "textEntityTypeCustomEmoji"
                )
            {
                return None;
            }
            let mut entity = e.clone();
            entity["offset"] = json!(start.checked_add(prefix)?);
            entity["length"] = json!(end.min(limit).min(source_len) - start);
            Some(entity)
        })
        .collect::<Vec<_>>())
}

// The pinned TDLib defaults message_reply_quote_length_max to 1024.
const QUOTE_LIMIT: usize = 1024;
const MAX_QUOTE_BLOCKS: usize = 32;

// TDLib can provide a quote from a rich message with an empty formattedText.
// Flatten its supported inline nodes while retaining UTF-16 entity offsets.
fn rich_quote(nodes: &V) -> V {
    fn append_text(value: &str, text: &mut String, remaining: &mut usize) {
        for ch in value.chars().take(*remaining) {
            text.push(ch);
            *remaining -= 1;
        }
    }
    fn append(
        node: &V,
        text: &mut String,
        entities: &mut Vec<V>,
        remaining: &mut usize,
        depth: usize,
    ) {
        if *remaining == 0 || depth >= 32 {
            return;
        }
        let start = text.encode_utf16().count();
        let kind = match ty(node) {
            "richTextPlain" => {
                append_text(s(&node["text"]), text, remaining);
                None
            }
            "richTextCustomEmoji" => {
                append_text(s(&node["alternative_text"]), text, remaining);
                Some(
                    json!({"@type": "textEntityTypeCustomEmoji", "custom_emoji_id": node["custom_emoji_id"]}),
                )
            }
            "richTextMathematicalExpression" => {
                append_text(s(&node["expression"]), text, remaining);
                None
            }
            "richTexts" => {
                for child in array(&node["texts"]) {
                    append(child, text, entities, remaining, depth + 1);
                    if *remaining == 0 {
                        break;
                    }
                }
                None
            }
            kind @ ("richTextBold"
            | "richTextItalic"
            | "richTextUnderline"
            | "richTextStrikethrough"
            | "richTextSpoiler"
            | "richTextSubscript"
            | "richTextSuperscript"
            | "richTextDateTime") => {
                append(&node["text"], text, entities, remaining, depth + 1);
                let entity = match kind {
                    "richTextBold" => Some("textEntityTypeBold"),
                    "richTextItalic" => Some("textEntityTypeItalic"),
                    "richTextUnderline" => Some("textEntityTypeUnderline"),
                    "richTextStrikethrough" => Some("textEntityTypeStrikethrough"),
                    "richTextSpoiler" => Some("textEntityTypeSpoiler"),
                    _ => None,
                };
                entity.map(|name| json!({"@type": name}))
            }
            _ => None,
        };
        let length = text.encode_utf16().count() - start;
        if let Some(kind) = kind.filter(|_| length > 0) {
            entities.push(
                json!({"@type": "textEntity", "offset": start, "length": length, "type": kind}),
            );
        }
    }
    let mut text = String::new();
    let mut entities = Vec::new();
    // One extra character lets clip() mark a truncated quote.
    let mut remaining = QUOTE_LIMIT + 1;
    // Each top-level element quotes a separate block. Inline richTexts above
    // concatenate their children. Count the inserted LF in subsequent offsets.
    for node in array(nodes).iter().take(MAX_QUOTE_BLOCKS) {
        let before = text.len();
        if before > 0 {
            text.push('\n');
        }
        let start = text.len();
        append(node, &mut text, &mut entities, &mut remaining, 0);
        if text.len() == start {
            text.truncate(before);
        }
        if remaining == 0 {
            break;
        }
    }
    json!({"text": text, "entities": entities})
}

pub fn content(row: &mut V, c: &V) {
    // updateMessageContent reuses an existing history row.
    if let Some(fields) = row.as_object_mut() {
        fields.remove("thumbWidth");
        fields.remove("thumbHeight");
    }
    row["sendPermission"] = json!(match ty(c) {
        "messagePhoto" => "can_send_photos",
        "messageVideo" => "can_send_videos",
        "messageAudio" => "can_send_audios",
        "messageDocument" => "can_send_documents",
        "messageVoiceNote" => "can_send_voice_notes",
        "messageVideoNote" => "can_send_video_notes",
        "messagePoll" | "messageChecklist" => "can_send_polls",
        "messageSticker" | "messageAnimation" | "messageGame" | "messageDice" | "messageWidget" =>
            "can_send_other_messages",
        _ => "can_send_basic_messages",
    });
    // Ephemeral media must never go through the ordinary download/viewer path.
    if row["ephemeral"] == true || c["is_secret"] == true {
        row["reply"] = V::Null;
        row["animatedEmoji"] = json!(false);
        row["text"] = json!("Исчезающее сообщение · просмотр пока недоступен");
        row["textStart"] = V::Null;
        row["media"] = V::Null;
        row["thumb"] = json!("");
        row["spoiler"] = json!(false);
        row["entities"] = json!([]);
    } else {
        row["animatedEmoji"] = json!(ty(c) == "messageAnimatedEmoji");
        let (display, start) = display_text(c);
        row["text"] = V::String(display);
        row["textStart"] = json!(start);
        row["media"] = media(c);
        let formatted = if ty(c) == "messageText" {
            &c["text"]
        } else {
            &c["caption"]
        };
        let spoiler = has_spoiler(formatted);
        row["spoiler"] = json!(spoiler || c["has_spoiler"] == true);
        let mini = if c["has_spoiler"] == true || c["is_secret"] == true {
            &V::Null
        } else {
            match ty(c) {
                "messagePhoto" => &c["photo"]["minithumbnail"],
                "messageVideo" => &c["video"]["minithumbnail"],
                "messageAnimation" => &c["animation"]["minithumbnail"],
                "messageVideoNote" => &c["video_note"]["minithumbnail"],
                _ => &V::Null,
            }
        };
        let thumb = s(&mini["data"]);
        row["thumb"] = json!(thumb);
        if !thumb.is_empty() {
            row["thumbWidth"] = json!(n(&mini["width"]).max(0));
            row["thumbHeight"] = json!(n(&mini["height"]).max(0));
        }
        let rendered = s(&row["text"]);
        let prefix = start.map(|i| rendered[..i].encode_utf16().count());
        let visible = start.map_or("", |i| &rendered[i..]);
        row["entities"] =
            prefix.map_or_else(|| json!([]), |p| display_entities(formatted, visible, p));
    }
    crate::engine::cards::apply(row, c);
    crate::engine::polls::apply(row, c);
}

// Preserve only bounded inline keyboard data. Callback data is kept as TDLib's
// base64 string and must be selected from the current row, never from the UI.
pub fn inline_keyboard(markup: &V) -> V {
    if ty(markup) != "replyMarkupInlineKeyboard" {
        return json!([]);
    }
    let mut budget = 8192_usize;
    let rows: Vec<V> = array(&markup["rows"])
        .iter()
        .take(16)
        .map(|row| {
            let buttons: Vec<V> = array(row)
                .iter()
                .take(8)
                .map(|button| {
                    let kind = &button["type"];
                    let key = match ty(kind) {
                        "inlineKeyboardButtonTypeCallback" => "data",
                        "inlineKeyboardButtonTypeUrl" => "url",
                        "inlineKeyboardButtonTypeCopyText" => "text",
                        _ => "",
                    };
                    let value = kind[key]
                        .as_str()
                        .filter(|value| value.len() <= 4096 && value.len() <= budget);
                    budget -= value.map_or(0, str::len);
                    json!({"text":clip(s(&button["text"]), 100),
                        "type":clip(ty(kind),64),"value":value})
                })
                .collect();
            json!(buttons)
        })
        .collect();
    json!(rows)
}

pub fn protected_message(properties: &V) -> bool {
    properties["has_protected_content_by_current_user"] == true
        || properties["has_protected_content_by_other_user"] == true
}

pub fn message(m: &V, sender: &str) -> V {
    let timed_text = ty(&m["self_destruct_type"]) == "messageSelfDestructTypeTimer"
        && ty(&m["content"]) == "messageText";
    let mut row = json!({
        "id": n(&m["id"]), "date": n(&m["date"]), "out": m["is_outgoing"] == true,
        "sender": clip(sender,80), "edited": n(&m["edit_date"]) > 0,
        "pinned": m["is_pinned"] == true,
        "pending": !m["sending_state"].is_null(),
        "failed": ty(&m["sending_state"]) == "messageSendingStateFailed",
        "timed": timed_text,
        "comments": comment_count(&m["interaction_info"]),
        "editable": m["is_outgoing"] == true && ty(&m["content"]) == "messageText" && m["sending_state"].is_null() && m["self_destruct_type"].is_null() && m["ephemeral_content"].is_null(),
        "ephemeral": (!m["self_destruct_type"].is_null() && !timed_text) || !m["ephemeral_content"].is_null()
    });
    if ty(&m["reply_markup"]) == "replyMarkupInlineKeyboard" {
        row["inlineKeyboard"] = inline_keyboard(&m["reply_markup"]);
    }
    content(&mut row, &m["content"]);
    let reply = &m["reply_to"];
    if ty(reply) == "messageReplyToMessage"
        && !timed_text
        && row["ephemeral"] != true
        && m["content"]["is_secret"] != true
    {
        row["reply"] = json!({"id": n(&reply["message_id"])});
        let quote = &reply["quote"];
        let rich;
        let mut limit = QUOTE_LIMIT;
        let formatted =
            if s(&quote["text"]["text"]).is_empty() && !array(&quote["rich_texts"]).is_empty() {
                // TDLib counts the quoted characters without the block separators.
                limit += array(&quote["rich_texts"]).len().min(MAX_QUOTE_BLOCKS) - 1;
                rich = rich_quote(&quote["rich_texts"]);
                &rich
            } else {
                &quote["text"]
            };
        let text = clip(s(&formatted["text"]), limit);
        if !text.is_empty() {
            row["reply"]["quote"] = json!({
                "manual": quote["is_manual"] == true,
                "entities": display_entities(formatted, &text, 0),
                "text": text
            });
        }
    }
    if row["card"].is_object() {
        row["cardExport"] = json!(m["can_be_saved"] == true);
    }
    crate::engine::albums::annotate(&mut row, m);
    if row["media"]["kind"] == "audio" {
        row["backgroundAudio"] = json!(m["can_be_saved"] == true);
    }
    row["reactions"] = m["interaction_info"]["reactions"]["reactions"].clone();
    row["canViewReactors"] =
        json!(m["interaction_info"]["reactions"]["can_get_added_reactions"] == true);
    row
}

pub fn comment_count(interaction: &V) -> Option<i64> {
    let reply = &interaction["reply_info"];
    (!reply.is_null()).then(|| n(&reply["reply_count"]).max(0))
}

#[derive(Default)]
pub struct History {
    pub rows: BTreeMap<i64, V>,
    pub loading: bool,
    pub older: bool,
    pub newer: bool,
    pub detached: bool,
    pub seeking_unread: bool,
    pub unread_scanned: i64,
    pub unread_stalls: u8,
    pub unread_focus: i64,
    pub suppress_seen: bool,
    pub page: u64,
    pub read: i64,
    pub deleted: Vec<i64>,
}

impl History {
    pub fn trim(&mut self, prepend: bool) {
        while self.rows.len() > WINDOW {
            if prepend {
                self.rows.pop_last();
                self.detached = true;
                self.newer = true;
            } else {
                self.rows.pop_first();
                self.older = true;
            }
        }
    }
    pub fn remove(&mut self, id: i64) {
        self.rows.remove(&id);
        if self.loading {
            self.deleted.push(id);
        }
    }
}
