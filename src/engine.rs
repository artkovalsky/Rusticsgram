use crate::model::*;
use serde_json::{json, Value as V};
use std::collections::HashMap;
pub(crate) mod albums;
mod auto_download;
mod cache;
pub(crate) mod cards;
mod chat_pins;
mod chat_search;
mod comments;
mod community;
#[cfg(test)]
mod community_tests;
mod diagnostics;
#[cfg(test)]
mod diagnostics_tests;
mod forum;
mod global_search;
mod inline;
mod markdown;
mod message_pins;
mod music;
pub(crate) mod polls;
mod profile;
mod proxy_list;
mod recipients;
mod reply_keyboard;
mod schedule;
mod scheduled_list;
mod selection;
mod shared_media;
mod sign_in;
mod sponsored;
mod sticker_catalog;
#[cfg(test)]
mod sticker_catalog_tests;
#[cfg(test)]
mod tests;
mod unread;
mod updates;

const EMOJI_LIMIT: i64 = 128 * 1024;
const STICKER_LIMIT: i64 = 256 * 1024;
const VIEWER_PRIORITY: i64 = 24;

// Changing offset/limit ends an earlier synchronous downloadFile for the same
// file. Small sticker originals can also be requested as reaction emoji.
fn sticker_download_limit(info: &V, file: i64, default: i64) -> i64 {
    if info["file"] != file || !matches!(s(&info["kind"]), "tgs" | "webm" | "webp") {
        return default;
    }
    // Unknown sizes must use the same initial window as a bounded preview.
    // Only an explicit viewer can continue if this estimate was too small.
    let size = n(&info["size"]);
    if size <= EMOJI_LIMIT {
        EMOJI_LIMIT
    } else if size <= STICKER_LIMIT {
        STICKER_LIMIT
    } else {
        default
    }
}

#[derive(Default)]
pub struct Engine {
    pub requests: Vec<V>,
    pub events: Vec<V>,
    pub closed: bool,
    auth: String,
    sign_in: sign_in::SignIn,
    params: V,
    foreground: bool,
    alerts: bool,
    inbox_started: bool,
    network_paused: bool,
    idle_requested: bool,
    chats: HashMap<i64, V>,
    users: HashMap<i64, String>,
    bots: HashMap<i64, bool>,
    secret: HashMap<i64, (String, String)>,
    stories: HashMap<i64, V>,
    me: i64,
    story_uploads: HashMap<(i64, i64), String>,
    // TDLib can assign a different temporary ID after replaying its durable queue.
    // Match only paths staged and marked for this account before the process stopped.
    recovering: HashMap<String, bool>,
    chat: i64,
    forum: Option<forum::Forum>,
    forum_online: bool,
    global_search: global_search::GlobalSearch,
    checking_forum: bool,
    inline_pending: Option<(u64, i64, u64)>,
    inline_serial: u64,
    reply_keyboard: Option<reply_keyboard::ReplyKeyboard>,
    reply_serial: u64,
    reply_pending: bool,
    pending_schedules: HashMap<schedule::ScheduleKey, schedule::PendingSchedule>,
    scheduled_view: scheduled_list::ScheduledView,
    reply_hidden: HashMap<i64, i64>,
    comments: Option<comments::Thread>,
    community: community::Community,
    community_serial: u64,
    history: History,
    chat_search: chat_search::ChatSearch,
    last_attachment: u64,
    attachment_sends: std::collections::HashSet<u64>,
    emoji_motion: Vec<i64>,
    // TDLib cancels downloads by file, even if several previews requested it.
    // Explicit viewer downloads are already tracked separately by self.download.
    file_consumers: Vec<(i64, V)>,
    polls: polls::Polls,
    pin_serial: u64,
    pending_pins: HashMap<(i64, bool), u64>,
    selection: Option<selection::Selection>,
    sticker_catalog: sticker_catalog::Catalog,
    selection_serial: u64,
    last_selection_token: i64,
    recipients: recipients::Recipients,
    recipient_forward_serial: u64,
    shared_media: shared_media::SharedMedia,
    ads: Vec<V>,
    ad_interval: usize,
    dirty_list: bool,
    dirty_history: bool,
    dirty_stories: bool,
    list_end: bool,
    loading_list: bool,
    folder_id: i64,
    folders: V,
    folder_main_position: usize,
    folder_counts: HashMap<i64, i64>,
    list_generation: u64,
    query: String,
    public_search: bool,
    results: Vec<i64>,
    generation: u64,
    download: i64,
    download_limit: i64,
    media_token: u64,
    music: music::Music,
    cache: cache::Cache,
    auto: auto_download::AutoDownload,
    uploads: HashMap<(i64, i64), String>,
    albums: albums::Albums,
    diagnostics: diagnostics::Diagnostics,
    proxies: proxy_list::ProxyList,
}

impl Engine {
    pub fn new(c: &V) -> Self {
        let dir = s(&c["dir"]);
        let params = json!({"@type":"setTdlibParameters", "database_directory":format!("{dir}/db"),
            "files_directory":format!("{dir}/files"), "database_encryption_key":c["key"],
            "use_file_database":true,"use_chat_info_database":true,"use_message_database":true,
            "use_secret_chats":true,"api_id":c["api"],"api_hash":c["hash"],
            "system_language_code":c["lang"],"device_model":c["model"],
            "system_version":c["system"],"application_version":env!("CARGO_PKG_VERSION"),"@extra":["init"]});
        let mut engine = Self {
            params,
            foreground: c["background"] != true,
            alerts: c["alerts"] == true,
            recovering: array(&c["pending"])
                .iter()
                .filter_map(|row| {
                    let path = s(&row["path"]);
                    (!path.is_empty()).then(|| (path.to_owned(), row["stale"] == true))
                })
                .collect(),
            ..Default::default()
        };
        engine.send(json!({"@type":"getOption","name":"version"}));
        engine
    }

    fn send(&mut self, mut req: V) {
        if ty(&req) == "downloadFile" && req["@extra"][0] != "autoFile" {
            self.auto.take_over(n(&req["file_id"]));
        }
        if ty(&req) == "downloadFile"
            && req["synchronous"] == true
            && req["@extra"][0] != "download"
        {
            let file = n(&req["file_id"]);
            if self.download == file {
                // A background preview must not lower an open viewer's priority.
                req["priority"] = json!(VIEWER_PRIORITY);
            }
            self.file_consumers.push((file, req["@extra"].clone()));
        }
        self.requests.push(req);
    }

    fn cancel_unused_download(&mut self, file: i64) {
        if self.download != file && !self.file_consumers.iter().any(|(id, _)| *id == file) {
            self.send(json!({"@type":"cancelDownloadFile","file_id":file,
                "only_if_pending":false,"@extra":["quiet"]}));
        }
    }

    fn cancel_emoji_motion(&mut self, token: Option<i64>) {
        self.emoji_motion
            .retain(|&t| token.is_some_and(|id| t != id));
        while let Some(index) = self.file_consumers.iter().position(|(_, extra)| {
            extra[0] == "emojiThumbFile"
                && extra[7] == true
                && token.is_none_or(|id| n(&extra[1]) == id)
        }) {
            let (file, extra) = self.file_consumers.swap_remove(index);
            self.cancel_unused_download(file);
            self.events.push(
                json!({"event":"emojiThumb","token":extra[1],"emoji":extra[2],
                "path":"","cancelled":true}),
            );
        }
    }
    fn folder_editor(&mut self, id: i64, folder: V) {
        self.events
            .push(json!({"event":"folderEditor","id":id,"folder":folder}));
    }
    fn error(&mut self, msg: &str) {
        self.events.push(json!({"event":"error","text":msg}));
    }
    fn online(&mut self) {
        self.send(json!({"@type":"setOption","name":"online","value":{
            "@type":"optionValueBoolean","value":self.foreground},"@extra":["quiet"]}));
    }
    fn configure_alerts(&mut self) {
        let count = if self.alerts { 8 } else { 0 };
        self.send(
            json!({"@type":"setOption","name":"notification_group_count_max",
            "value":{"@type":"optionValueInteger","value":count},"@extra":["quiet"]}),
        );
    }
    fn clear_transient_views(&mut self) {
        self.forget_forum_account();
        self.selection = None;
        self.clear_panels();
    }
    fn clear_message_actions(&mut self) {
        self.clear_auto_visible();
        self.attachment_sends.clear();
        self.polls.clear();
        self.pending_pins.clear();
    }
    fn clear_panels(&mut self) {
        self.clear_sticker_catalog();
        self.close_cache();
        self.reset_auto_profile();
        self.community = Default::default();
        self.clear_message_actions();
        self.global_reset();
        self.clear_chat_search();
        self.clear_shared_media();
        self.scheduled_view = Default::default();
        self.recipients = Default::default();
    }
    fn authorize(&mut self, a: &V) {
        if ty(a).strip_prefix("authorizationState") != Some(self.auth.as_str()) {
            self.close_proxies();
            self.diagnostics_invalidate();
        }
        if self.auth == "Ready" && ty(a) != "authorizationStateReady" {
            self.me = 0;
            self.stop_music();
            self.clear_transient_views();
        }
        self.auth = ty(a)
            .strip_prefix("authorizationState")
            .unwrap_or_default()
            .into();
        match self.auth.as_str() {
            "WaitTdlibParameters" => {
                self.send(json!({"@type":"setOption","name":"use_storage_optimizer",
                    "value":{"@type":"optionValueBoolean","value":true},"@extra":["quiet"]}));
                let params = self.params.take();
                self.send(params);
                return;
            }
            "Ready" => {
                self.online();
                self.configure_alerts();
                if self.recovering.values().any(|stale| *stale) {
                    self.send(json!({"@type":"setAlarm","seconds":60.0,"@extra":["sweep"]}));
                }
                self.start_inbox();
            }
            "Closed" => self.closed = true,
            _ => {}
        }
        self.sign_in_prompt(a);
    }
    fn resume_network(&mut self) {
        self.idle_requested = false;
        if std::mem::take(&mut self.network_paused) {
            self.send(json!({"@type":"setNetworkType","type":{"@type":"networkTypeOther"},"@extra":["quiet"]}));
        }
    }
    fn start_inbox(&mut self) {
        if self.foreground && !self.inbox_started {
            self.inbox_started = true;
            self.send(json!({"@type":"getMe","@extra":["me"]}));
            self.load_list();
            self.send(json!({"@type":"loadActiveStories","story_list":{"@type":"storyListMain"},"@extra":["quiet"]}));
        }
    }
    fn load_list(&mut self) {
        if self.loading_list || self.list_end {
            return;
        }
        self.loading_list = true;
        let list = match self.folder_id {
            -1 => json!({"@type":"chatListArchive"}),
            0 => json!({"@type":"chatListMain"}),
            id => json!({"@type":"chatListFolder","chat_folder_id":id}),
        };
        self.send(json!({"@type":"loadChats","chat_list":list,"limit":64,"@extra":["load",self.list_generation]}));
    }
    fn history_page(&mut self, from: i64) {
        if self.history.loading {
            return;
        }
        if from == 0 && self.history.rows.is_empty() {
            self.history.detached = false;
            self.history.newer = false;
        }
        self.history.loading = true;
        self.history.page += 1;
        self.history.deleted.clear();
        self.request_history(
            from,
            0,
            40,
            json!(["history", self.generation, self.history.page, from]),
        );
    }

    fn request_history(&mut self, from: i64, offset: i32, limit: i32, extra: V) {
        let mut req = json!({"@type":"getChatHistory","chat_id":self.chat,"from_message_id":from,
            "offset":offset,"limit":limit,"@extra":extra});
        if self.topic_id() != 0 {
            req["@type"] = json!("getForumTopicHistory");
            req["forum_topic_id"] = json!(self.topic_id());
        } else {
            req["only_local"] = json!(false);
        }
        self.send(req);
    }
    fn leave(&mut self) {
        self.cancel_emoji_motion(None);
        self.close_cache();
        self.community = Default::default();
        self.selection = None;
        self.clear_message_actions();
        self.clear_chat_search();
        self.clear_shared_media();
        self.global_search.pending = None;
        self.scheduled_view = Default::default();
        self.inline_pending = None;
        self.reply_keyboard = None;
        self.reply_pending = false;
        self.reply_serial += 1;
        self.comments = None;
        self.forum = None;
        self.checking_forum = false;
        self.clear_sticker_catalog();
        if self.chat != 0 {
            self.send(json!({"@type":"closeChat","chat_id":self.chat,"@extra":["quiet"]}));
        }
        self.cancel_media();
        self.chat = 0;
        self.generation += 1;
        self.history = History::default();
        self.ads.clear();
        self.dirty_history = false;
        self.dirty_list = true;
    }
    fn open(&mut self, id: i64) {
        self.open_with_unread(id, false);
    }

    fn open_with_unread(&mut self, id: i64, open_unread: bool) {
        if !self.chats.contains_key(&id) {
            self.error("Обновите список чатов");
            return;
        }
        self.leave();
        self.chat = id;
        let user = n(&self.chats[&id]["user"]);
        if user > 0 && self.chats[&id]["bot"].is_null() {
            self.send(json!({"@type":"getUser","user_id":user,"@extra":["botUser",user]}));
        }
        self.send(json!({"@type":"openChat","chat_id":id}));
        self.refresh_reply_keyboard();
        let supergroup = n(&self.chats[&id]["supergroup"]);
        if supergroup != 0 && self.chats[&id]["channel"] != true {
            self.checking_forum = true;
            self.send(json!({"@type":"getSupergroup","supergroup_id":supergroup,"@extra":["forumCheck",self.generation,open_unread]}));
        } else {
            self.open_history(open_unread);
        }
    }

    fn open_history(&mut self, open_unread: bool) {
        let id = self.chat;
        self.history.read = n(&self.chats[&id]["readInbox"]);
        if !open_unread || !self.seek_unread() {
            self.history_page(0);
        }
        if self.chats[&id]["channel"] == true {
            self.send(json!({"@type":"getChatSponsoredMessages","chat_id":id,"@extra":["ads",self.generation]}));
        }
        self.dirty_history = true;
    }

    fn cancel_media(&mut self) {
        self.media_token += 1;
        let file = std::mem::take(&mut self.download);
        if file != 0 {
            self.cancel_unused_download(file);
        }
    }

    fn preview_fits_viewer(&self, file: i64, limit: i64) -> bool {
        self.download != file || self.download_limit == limit
    }

    fn request_media_file(&mut self, info: &V, limit: i64, max: i64) {
        self.download = n(&info["file"]);
        self.download_limit = limit;
        self.send(json!({"@type":"downloadFile","file_id":self.download,"priority":VIEWER_PRIORITY,
            "offset":0,"limit":limit,"synchronous":true,"@extra":["download",self.media_token,info,max]}));
    }

    fn download(&mut self, mut info: V, source: V) {
        let file = n(&info["file"]);
        if file == 0 {
            self.error("Этот формат пока не поддерживается");
            return;
        }
        let max = match s(&info["kind"]) {
            "tgs" => 2,
            "photo" | "webp" | "gif" | "gifVideo" => 16,
            "voice" => 24,
            "webm" => 2,
            "document" => 32,
            _ => 64,
        } * 1024
            * 1024;
        if n(&info["size"]) > max {
            self.error("Размер файла превышает лимит экономного режима");
            return;
        }
        let limit = sticker_download_limit(&info, file, max);
        info["source"] = source;
        self.request_media_file(&info, limit, max);
        self.events.push(json!({"event":"loading"}));
    }

    // Finish the matching pending action even if the request never reaches TDLib.
    fn reject_send(&mut self, c: &V) {
        if matches!(s(&c["cmd"]), "voice" | "videoNote" | "photo" | "file")
            && c.get("sendAt").is_some()
            && self.auth == "Ready"
            && self.foreground
            && self.chat != 0
            && n(&c["chat"]) == self.chat
            && c["generation"] == self.generation
            && n(&c["topic"]) == self.topic_id()
        {
            self.events.push(schedule::upload_draft(c));
        } else if matches!(s(&c["cmd"]), "text" | "edit") {
            self.events
                .push(json!({"event":"sent","chat":c["chat"],"token":c["token"],"ok":false}));
        } else if matches!(
            s(&c["cmd"]),
            "voice" | "videoNote" | "photo" | "file" | "postStory"
        ) {
            self.events
                .push(json!({"event":"cleanup","path":c["file"]}));
        }
    }

    // Each confirmed poll or card is independent. Track only its token, never the
    // contact details, coordinates or poll contents, while awaiting TDLib's reply.
    fn send_attachment(&mut self, c: &V, input: V) {
        let token = c["token"].as_u64().unwrap_or_default();
        if token <= self.last_attachment {
            return;
        }
        self.last_attachment = token;
        self.attachment_sends.insert(token);
        let mut req = json!({"@type":"sendMessage","chat_id":self.chat,"topic_id":self.topic_key(),
            "input_message_content":input,"@extra":["attachment",token,self.generation,self.chat,self.topic_id(),c["cmd"]]});
        if n(&c["reply"]) > 0 {
            req["reply_to"] = json!({"@type":"inputMessageReplyToMessage","message_id":c["reply"]});
        }
        self.send(req);
    }

    fn compose(&mut self, c: &V) {
        let id = self.chat;
        if c["cmd"] == "sticker"
            && c.get("generation").is_some()
            && !self.catalog_sticker_send_allowed(c)
        {
            self.reject_send(c);
            if self.foreground && c["generation"] == self.generation && n(&c["chat"]) == self.chat {
                self.error("Стикер недоступен. Проверьте подключение и права чата");
            }
            return;
        }
        if id == 0
            || n(&c["chat"]) != id
            || n(&c["topic"]) != self.topic_id()
            || self.checking_forum
            || (self.forum.is_some() && self.topic_id() == 0)
            || self
                .topic_snapshot()
                .is_some_and(|topic| self.topic_read_only(topic))
        {
            self.reject_send(c);
            return;
        }
        let quotes = !self
            .chats
            .get(&id)
            .is_some_and(|chat| n(&chat["secret"]) != 0);
        let mut extra = json!(["sent", id]);
        let input = match s(&c["cmd"]) {
            "videoNote" => {
                if !(1..=60).contains(&n(&c["duration"])) || !(1..=640).contains(&n(&c["length"])) {
                    self.reject_send(c);
                    self.error("Некорректный видеокружок");
                    return;
                }
                extra = json!(["upload", id, c["file"]]);
                json!({"@type":"inputMessageVideoNote","video_note":{"@type":"inputVideoNote",
                    "video_note":{"@type":"inputFileLocal","path":c["file"]},"duration":c["duration"],"length":c["length"]}})
            }
            "voice" => {
                extra = json!(["upload", id, c["file"]]);
                json!({"@type":"inputMessageVoiceNote","voice_note":{"@type":"inputVoiceNote",
                    "voice_note":{"@type":"inputFileLocal","path":c["file"]},"duration":c["duration"],"waveform":""}})
            }
            "photo" | "file" => {
                extra = json!(["upload", id, c["file"]]);
                let file = json!({"@type":"inputFileLocal","path":c["file"]});
                let caption = markdown::formatted(s(&c["caption"]), c["markdown"] != false, quotes);
                if c["cmd"] == "photo" {
                    json!({"@type":"inputMessagePhoto","photo":{"@type":"inputPhoto","photo":file,
                        "width":c["width"],"height":c["height"],"added_sticker_file_ids":[]},"caption":caption})
                } else {
                    json!({"@type":"inputMessageDocument","document":{"@type":"inputDocument","document":file,
                        "disable_content_type_detection":true},"caption":caption})
                }
            }
            "sticker" => json!({"@type":"inputMessageSticker","sticker":{"@type":"inputSticker",
                "sticker":{"@type":"inputFileId","id":c["file"]},"width":c["width"],"height":c["height"]},"emoji":c["emoji"]}),
            _ => {
                let text = s(&c["text"]);
                if text.trim().is_empty() {
                    self.reject_send(c);
                    self.error("Введите текст сообщения");
                    return;
                }
                if text.encode_utf16().count() > 4096 {
                    self.reject_send(c);
                    self.error("Слишком длинное сообщение");
                    return;
                }
                extra = json!(["text", id, c["token"]]);
                let entities = array(&c["customEmoji"]);
                let formatted = if entities.is_empty() {
                    markdown::formatted(text, c["markdown"] != false, quotes)
                } else {
                    let units: Vec<u16> = text.encode_utf16().collect();
                    let len = units.len();
                    let mut valid = Vec::new();
                    for entity in entities {
                        let start = n(&entity["offset"]);
                        let length = n(&entity["length"]);
                        let emoji_id = n(&entity["id"]);
                        if start < 0
                            || start > len as i64
                            || length <= 0
                            || length > len as i64
                            || emoji_id == 0
                            || (start as usize)
                                .checked_add(length as usize)
                                .is_none_or(|end| end > len)
                            || ((start as usize) < len
                                && (0xdc00..=0xdfff).contains(&units[start as usize]))
                            || ((start as usize + length as usize) < len
                                && (0xdc00..=0xdfff)
                                    .contains(&units[start as usize + length as usize]))
                        {
                            self.reject_send(c);
                            self.error("Некорректный диапазон emoji");
                            return;
                        }
                        valid.push(json!({"@type":"textEntity","offset":start,"length":length,
                            "type":{"@type":"textEntityTypeCustomEmoji","custom_emoji_id":entity["id"]}}));
                    }
                    valid.sort_by_key(|entity| n(&entity["offset"]));
                    if valid.windows(2).any(|pair| {
                        n(&pair[0]["offset"]) + n(&pair[0]["length"]) > n(&pair[1]["offset"])
                    }) {
                        self.reject_send(c);
                        self.error("Некорректный диапазон emoji");
                        return;
                    }
                    markdown::with_custom_emoji(text, c["markdown"] != false, quotes, valid)
                };
                json!({"@type":"inputMessageText","text":formatted,"clear_draft":true})
            }
        };
        let mut req = if c["cmd"] == "edit" {
            json!({"@type":"editMessageText","chat_id":id,"message_id":c["id"],"input_message_content":input,"@extra":extra})
        } else {
            json!({"@type":"sendMessage","chat_id":id,"topic_id":self.topic_key(),"input_message_content":input,"@extra":extra})
        };
        if (c["silent"] == true || c.get("sendAt").is_some()) && !self.delivery_options(c, &mut req)
        {
            self.reject_send(c);
            return;
        }
        if c["cmd"] == "sticker" && c.get("generation").is_some() && c.get("sendAt").is_none() {
            // Validate the selection in its original page, then address the
            // reply to the page that will actually receive the send result.
            if c["latest"] == true && self.history.detached {
                if self.topic_id() != 0 {
                    self.open_topic(self.topic_id());
                } else {
                    self.open(id);
                }
            }
            req["@extra"] = json!(["sent", id, self.generation, self.topic_id()]);
        }
        if n(&c["reply"]) != 0 {
            req["reply_to"] = json!({"@type":"inputMessageReplyToMessage","message_id":c["reply"]});
        }
        self.send(req);
    }

    pub fn command(&mut self, c: &V) {
        let id = n(&c["id"]);
        let value = s(&c["value"]);
        let cmd = s(&c["cmd"]);
        if cmd.starts_with("cache") {
            self.cache_command(c);
            return;
        }
        if cmd.starts_with("comment") {
            if self.auth == "Ready" && self.foreground {
                self.comment_command(c);
            }
            return;
        }
        match cmd {
            "autoDownload" => self.set_auto_download(c),
            "community" if self.foreground && self.auth == "Ready" => self.community_command(c),
            "recipientsSearch" if self.foreground => self.recipients_search(c),
            "recipientsClose" => self.recipients_close(n(&c["session"])),
            "globalSearch" | "globalMore" | "globalOpen" | "globalClose" => self.global_command(c),
            "chatSearch" | "chatSearchStep" | "chatSearchClose" => self.chat_search_command(c),
            "sharedMedia" | "sharedMediaNext" | "sharedMediaJump" | "sharedMediaClose" => self.shared_media_command(c),
            "scheduledList" | "cancelScheduled" | "reschedule" => self.scheduled_command(c),
            "replyKeyboardPress" => self.reply_keyboard_press(c),
            "profile" if self.auth == "Ready" && self.foreground && self.chat==n(&c["chat"]) =>
                self.profile_open(n(&c["token"])),
            "avatar" => {
                let file = n(&c["file"]);
                if self.foreground && self.auth=="Ready" && file > 0 && self.chats.get(&id).is_some_and(|chat| n(&chat["avatarFile"]) == file) {
                    self.send(json!({"@type":"downloadFile","file_id":file,"priority":3,
                        "offset":0,"limit":0,"synchronous":true,"@extra":["avatar",id,file,c["token"]]}));
                } else {
                    self.events.push(json!({"event":"avatar","id":id,"file":file,"token":c["token"],"path":""}));
                }
            }
            "close" => { self.close_proxies(); self.diagnostics_invalidate(); self.stop_music(); self.clear_transient_views(); self.send(json!({"@type":"close"})); },
            "logout" => { self.close_proxies(); self.diagnostics_invalidate(); self.stop_music(); self.clear_transient_views(); self.send(json!({"@type":"logOut"})); },
            "idle" if !self.foreground && self.auth=="Ready" => self.idle_requested=true,
            "foreground" => {
                if c["active"]==true { self.resume_network(); }
                if self.chat!=0 && self.foreground!=(c["active"]==true) && self.auth=="Ready" {
                    self.send(json!({"@type":if c["active"]==true {"openChat"}else{"closeChat"},"chat_id":self.chat,"@extra":["quiet"]}));
                }
                self.foreground = c["active"]==true;
                if self.foreground {
                    self.resume_unread();
                    self.refresh_missing_topic_counts();
                } else { self.pause_unread(); }
                if self.auth=="Ready" { self.online(); self.start_inbox(); }
                if !self.foreground {
                    self.cancel_emoji_motion(None);
                    self.close_proxies();
                    self.diagnostics_invalidate();
                    self.pause_selection();
                    self.clear_panels();
                    self.cancel_media();
                }
            }
            "auth" | "resend" | "qrLogin" | "register" | "cancelLogin" => self.sign_in_command(c),
            "connectionDiagnostics" => self.diagnostics_start(c),
            "savedProxies" => self.proxies_command(c),
            "connectionDiagnosticsClose" => self.diagnostics_close(n(&c["token"])),
            "proxy" => {
                let Some(proxy)=diagnostics::mtproto(c) else {
                    self.error("Укажите адрес, порт и секрет прокси"); return;
                };
                self.close_proxies();
                self.diagnostics_invalidate();
                self.send(json!({"@type":"addProxy","proxy":proxy,
                    "enable":true,"comment":"Rusticsgram","@extra":["proxy"]}));
            }
            "noProxy" => { self.close_proxies(); self.diagnostics_invalidate(); self.send(json!({"@type":"disableProxy","@extra":["noProxy"]})); },
            // Simple Push has no Telegram JSON payload. Reasserting online=false
            // triggers TDLib's connection liveness check (also done at Ready).
            "wake" => {
                self.resume_network();
                if self.auth=="Ready" && !self.foreground {self.online();}
            },
            "album" => self.send_album(c),
            _ if self.auth!="Ready" => self.reject_send(c),
            "alerts" => {
                self.alerts=c["enabled"]==true;
                self.configure_alerts();
            }
            "push" if value.is_empty() || value.starts_with("https://") => {
                let device = if c["web"]==true {
                    json!({"@type":"deviceTokenWebPush","endpoint":value,
                        "p256dh_base64url":s(&c["publicKey"]),"auth_base64url":s(&c["authKey"])})
                } else {
                    json!({"@type":"deviceTokenSimplePush","endpoint":value})
                };
                self.send(json!({"@type":"registerDevice","device_token":device,
                    "other_user_ids":[],"@extra":["push",c["token"],c["revision"]]}));
            }
            "call" => {
                let r=&c["request"];
                if ty(r)=="createCall" && self.user_bot(n(&r["user_id"])) != Some(false) {
                    self.error("Звонок пока недоступен");
                } else if matches!(ty(r),"createCall"|"acceptCall"|"discardCall"|"sendCallSignalingData") {
                    self.send(r.clone());
                }
            }
            "folderNew" => self.folder_editor(0,json!({
                "@type":"chatFolder","name":{"@type":"chatFolderName","text":{"@type":"formattedText","text":"","entities":[]},"animate_custom_emoji":false},
                "icon":{"@type":"chatFolderIcon","name":""},"color_id":-1,"is_shareable":false,
                "pinned_chat_ids":[],"included_chat_ids":[],"excluded_chat_ids":[],
                "exclude_muted":false,"exclude_read":false,"exclude_archived":false,
                "include_contacts":false,"include_non_contacts":false,"include_bots":false,
                "include_groups":false,"include_channels":false
            })),
            "folderEdit" => {
                let id=n(&c["id"]);
                if id>0 { self.send(json!({"@type":"getChatFolder","chat_folder_id":id,"@extra":["folderEditor",id]})); }
            }
            "folderSave" => {
                let id=n(&c["id"]);
                let folder=&c["folder"];
                let name=s(&folder["name"]["text"]["text"]);
                if ty(folder)!="chatFolder" || name.trim().is_empty() || name.chars().count()>12 || name.contains(['\n','\r']) {
                    self.error("Название папки должно содержать до 12 символов в одну строку");
                } else if id>0 {
                    self.send(json!({"@type":"editChatFolder","chat_folder_id":id,"folder":folder,"@extra":["folderSave"]}));
                } else {
                    self.send(json!({"@type":"createChatFolder","folder":folder,"@extra":["folderSave"]}));
                }
            }
            "folderDelete" => {
                let id=n(&c["id"]);
                if id>0 { self.send(json!({"@type":"deleteChatFolder","chat_folder_id":id,"leave_chat_ids":[],"@extra":["folderDelete"]})); }
            }
            "folder" => {
                let id=n(&c["id"]);
                if id < -1 || (id > 0 && !array(&self.folders).iter().any(|folder| n(&folder["id"]) == id)) {
                    return;
                }
                self.folder_id=id;
                self.list_generation+=1;
                self.loading_list=false;
                self.list_end=false;
                self.dirty_list=true;
                self.load_list();
            }
            "more" => self.load_list(),
            "refresh" => { self.list_end=false; self.load_list(); }
            "find" => {
                self.query=value.trim().into();
                self.public_search=false;
                self.results.clear();
                self.dirty_list=true;
                if !self.query.is_empty() {
                    self.send(json!({"@type":"searchChats","query":self.query,"limit":50,"@extra":["find",self.query]}));
                }
            }
            "public" if self.chat==0 => {
                let name = value.trim().trim_start_matches('@');
                if !(1..=32).contains(&name.len()) || !name.bytes().all(|b| b.is_ascii_alphanumeric() || b==b'_') {
                    self.error("Проверьте имя пользователя"); return;
                }
                self.public_search=true;
                self.query=value.trim().into();
                self.results.clear();
                self.dirty_list=true;
                self.send(json!({"@type":"searchPublicChat","username":name,"@extra":["public",self.query]}));
            }
            "pinChat" => self.pin_chat(c),
            "pinMessage" => self.pin_message(c),
            "selection" => self.selection_command(c),
            "archiveChat" if self.foreground && self.auth=="Ready" && id!=0 => {
                if let Some(chat)=self.chats.get(&id) {
                    let archived=array(&chat["positions"]).iter().any(|position|
                        chat_list_key(&position["list"])==Some(-1) && n(&position["order"])>0);
                    if archived==(c["restore"]==true) {
                        let list = if archived { "chatListMain" } else { "chatListArchive" };
                        self.send(json!({"@type":"addChatToList","chat_id":id,"chat_list":{"@type":list},"@extra":["archiveChat"]}));
                    }
                }
            }
            "open" => self.open_with_unread(id,c["openUnread"]==true),
            "inlineButton" => self.click_inline(c),
            "back" => { if !self.back_from_topic() { self.leave(); } }
            "forumPage" if self.chat==n(&c["chat"]) && self.generation==c["generation"].as_u64().unwrap_or_default() =>
                self.forum_page(c["refresh"]==true),
            "forumOpen" if self.foreground && self.chat==n(&c["chat"]) && self.topic_id()==0
                && self.generation==c["generation"].as_u64().unwrap_or_default() => self.open_topic_with_unread(id,c["openUnread"]==true),
            "forumManage" => self.forum_manage(c),
            "latest" if self.topic_id()!=0 => self.open_topic(self.topic_id()),
            "latest" if self.chat!=0 && self.forum.is_none() => self.open(self.chat),
            "older" if self.history.older && !self.history.loading => {
                if let Some((&first,_))=self.history.rows.first_key_value() {self.history_page(first);}
            }
            "unread" if self.unread_scope(c) && !self.history.seeking_unread => {
                self.seek_unread();
            }
            "newer" if self.unread_scope(c) => self.newer_page(),
            "seen" if self.foreground && self.chat!=0 && n(&c["chat"])==self.chat
                && (c["generation"].is_null() || c["generation"]==self.generation)
                && (c["topic"].is_null() || c["topic"]==self.topic_id())
                && (c["page"].is_null() || c["page"]==self.history.page)
                && !self.history.seeking_unread && !self.history.suppress_seen => {
                self.auto_visible(c);
                let ids:Vec<i64>=array(&c["ids"]).iter().map(n).filter(|k|
                    self.history.rows.get(k).is_some_and(|m| m["ephemeral"]!=true && m["out"]!=true)
                    && *k>self.history.read).collect();
                if let Some(latest)=ids.iter().max() {
                    self.history.read = *latest;
                    self.send(json!({"@type":"viewMessages","chat_id":self.chat,"message_ids":ids,
                        "source":{"@type":if self.topic_id()==0 {"messageSourceChatHistory"} else {"messageSourceForumTopicHistory"}},
                        "force_read":true,"@extra":["quiet"]}));
                }
            }
            "typing" if self.chat!=0 && !self.checking_forum && (self.forum.is_none() || self.topic_id()!=0) => {
                let action=if c["active"]==true {"chatActionTyping"} else {"chatActionCancel"};
                self.send(json!({"@type":"sendChatAction","chat_id":self.chat,"topic_id":self.topic_key(),"action":{"@type":action},"@extra":["quiet"]}));
            }
            "sendCard" => self.card_command(c),
            "votePoll"|"sendPoll" => self.poll_command(c),
            "text"|"edit"|"voice"|"videoNote"|"sticker"|"photo"|"file" => self.compose(c),
            "checkStory" if self.chat==0 => {
                if self.me<=0 { self.error("Профиль ещё загружается. Попробуйте через несколько секунд"); return; }
                self.send(json!({"@type":"createPrivateChat","user_id":self.me,"force":false,
                    "@extra":["storySelf",self.generation,c["token"]]}));
            }
            "postStory" => {
                if self.chat!=0 || self.me<=0 || self.me!=n(&c["owner"]) {
                    self.events.push(json!({"event":"cleanup","path":c["file"]}));
                    self.error("Аккаунт изменился. История не опубликована");
                    return;
                }
                self.send(json!({"@type":"postStory","chat_id":self.me,
                    "content":{"@type":"inputStoryContentPhoto","photo":{"@type":"inputFileLocal","path":c["file"]},
                        "added_sticker_file_ids":[]},
                    "caption":{"@type":"formattedText","text":s(&c["caption"]),"entities":[]},
                    "privacy_settings":{"@type":"storyPrivacySettingsContacts","except_user_ids":[]},
                    "active_period":86400,"is_posted_to_chat_page":false,"protect_content":true,
                    "album_ids":[],"@extra":["posted",self.me,c["file"]]}));
            }
            "stickers" => self.send(json!({"@type":"getRecentStickers","is_attached":false,"@extra":["stickers",self.generation]})),
            "stickerSets" if self.foreground && self.chat==n(&c["chat"]) => self.send(json!({"@type":"getInstalledStickerSets","sticker_type":{"@type":"stickerTypeRegular"},"@extra":["stickerSets",self.generation]})),
            "stickerCatalog" => self.sticker_catalog_command(c),
            "emojiSets" if self.foreground && self.chat==n(&c["chat"]) => self.send(json!({"@type":"getInstalledStickerSets","sticker_type":{"@type":"stickerTypeCustomEmoji"},"@extra":["emojiSets",self.generation]})),
            "stickerSet" if self.foreground && self.chat==n(&c["chat"]) && n(&c["set"])!=0 => self.send(json!({"@type":"getStickerSet","set_id":c["set"],"@extra":["stickerSet",self.generation]})),
            "emojiSet" if self.foreground && self.chat==n(&c["chat"]) && n(&c["set"])!=0 => self.send(json!({"@type":"getStickerSet","set_id":c["set"],"@extra":["emojiSet",self.generation]})),
            "openCustomEmoji" if self.foreground && self.chat==n(&c["chat"]) && n(&c["emoji"])!=0 && self.history.rows.contains_key(&id) => self.send(json!({"@type":"getCustomEmojiStickers","custom_emoji_ids":[c["emoji"]],"@extra":["openCustomEmoji",self.generation,id,c["emoji"]]})),
            "stickerThumb" => {
                let preview = self.history.rows.get(&id).and_then(|row| sticker_preview(row, n(&c["file"])));
                if self.foreground && self.chat == n(&c["chat"]) {
                    if let Some(preview) = preview {
                        let limit = sticker_download_limit(&self.history.rows[&id]["media"], n(&preview["file"]), STICKER_LIMIT);
                        if !self.preview_fits_viewer(n(&preview["file"]),limit) {
                            self.events.push(json!({"event":"stickerThumb","token":c["token"],"path":""}));
                            return;
                        }
                        self.send(json!({"@type":"downloadFile","file_id":preview["file"],"priority":1,"offset":0,"limit":limit,"synchronous":true,
                            "@extra":["stickerThumbFile",c["token"],self.generation,id,preview["format"],preview["file"]]}));
                        return;
                    }
                }
                self.events.push(json!({"event":"stickerThumb","token":c["token"],"path":""}));
            }
            "cancelEmojiMotion" => self.cancel_emoji_motion(Some(n(&c["token"]))),
            "emojiThumb" => {
                if self.foreground && n(&c["emoji"])!=0 {
                    let mode=if c["reaction"]!=true {""} else if c["animate"]==true {"motion"} else {"still"};
                    if mode=="motion" {
                        // Android has two requests in flight. Bound abandoned metadata lookups too.
                        if self.emoji_motion.len()>=8 { self.emoji_motion.remove(0); }
                        self.emoji_motion.push(n(&c["token"]));
                    }
                    self.send(json!({"@type":"getCustomEmojiStickers","custom_emoji_ids":[c["emoji"]],
                        "@extra":["emojiThumbMeta",c["token"],c["emoji"],mode,self.generation]}));
                } else { self.events.push(json!({"event":"emojiThumb","token":c["token"],"emoji":c["emoji"],"path":""})); }
            }
            "secret" if id>0 => self.send(json!({"@type":"createNewSecretChat","user_id":id,"@extra":["secret",self.generation]})),
            "timer" if self.chat!=0 && self.chat==n(&c["chat"]) => {
                let seconds=n(&c["seconds"]);
                if self.chats.get(&self.chat).is_some_and(|chat|n(&chat["secret"])!=0)
                    && matches!(seconds,0|10|30|60|3600|86400|604800) {
                    self.send(json!({"@type":"setChatMessageAutoDeleteTime","chat_id":self.chat,
                        "message_auto_delete_time":seconds}));
                }
            }
            "reactionChoices" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.history.rows.contains_key(&id) => {
                self.send(json!({"@type":"getMessageAvailableReactions","chat_id":self.chat,"message_id":id,"row_size":8,"@extra":["reactionChoices",self.generation,id,c["token"]]}));
            }
            "reactionPeople" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"])
                && self.history.rows.get(&id).is_some_and(|row| row["canViewReactors"]==true) => {
                let offset=s(&c["offset"]);
                if offset.len()<=1024 {
                    self.send(json!({"@type":"getMessageAddedReactions","chat_id":self.chat,
                        "message_id":id,"offset":offset,"limit":40,
                        "@extra":["reactionPeople",self.generation,id,c["token"]]}));
                }
            }
            "reaction" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.generation as i64==n(&c["generation"]) && self.history.rows.contains_key(&id) => {
                let reaction=&c["reaction"];
                if matches!(ty(reaction),"reactionTypeEmoji" | "reactionTypeCustomEmoji") {
                    let mut request=json!({"@type":if c["remove"]==true {"removeMessageReaction"} else {"addMessageReaction"},"chat_id":self.chat,"message_id":id,"reaction_type":reaction,"@extra":["reactionResult",self.generation,id]});
                    if c["remove"]!=true { request["is_big"]=json!(false); request["update_recent_reactions"]=json!(true); }
                    self.send(request);
                }
            }
            "copy" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.history.rows.contains_key(&id) => {
                self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,
                    "@extra":["copyCheck",self.generation,id]}));
            }
            "deleteChoices" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.history.rows.contains_key(&id) => {
                self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,"@extra":["deleteChoices",self.generation,id,self.chat,c["token"]]}));
            }
            "deleteMessage" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && n(&c["generation"])==self.generation as i64 && self.history.rows.contains_key(&id) => {
                self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,"@extra":["deleteConfirm",self.generation,id,self.chat,c["revoke"]]}));
            }
            "forwardList" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.history.rows.contains_key(&id) => {
                if !self.export_allowed() { self.error("Пересылка из этого чата недоступна"); return; }
                self.events.push(json!({"event":"forwardChoices","chat":self.chat,"message":id,"generation":self.generation}));
            }
            "forward" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.generation as i64==n(&c["generation"]) && self.history.rows.contains_key(&id) => {
                let target=n(&c["target"]);
                let row=&self.history.rows[&id];
                if !self.export_allowed() || row["timed"]==true || row["ephemeral"]==true || row["pending"]==true {
                    self.error("Пересылка недоступна"); return;
                }
                self.recipient_forward(target,id);
            }
            "media" if self.foreground && self.chat != 0 => {
                if c["playlist"] == true && (c["chat"] != self.chat || c["generation"] != self.generation
                    || n(&c["topic"]) != self.topic_id()) {return;}
                self.cancel_media();
                if c["playlist"] == true && self.start_music(id) { return; }
                if let Some(row)=self.history.rows.get(&id) {
                    if row["media"]["kind"]=="document" {
                        self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,
                            "@extra":["saveCheck",self.media_token,id,row["media"]["file"]]}));
                    } else if matches!(s(&row["media"]["kind"]), "audio" | "gif" | "gifVideo") {
                        let caption = if row["spoiler"] == true {
                            ""
                        } else {
                            s(&row["text"]).split_once('\n').map_or("", |(_, caption)| caption)
                        };
                        self.download(row["media"].clone(),json!({"chat":self.chat,"message":id,
                            "title":row["media"]["title"],"performer":row["media"]["performer"],"caption":caption}));
                    } else {
                        self.download(row["media"].clone(),json!({"chat":self.chat,"message":id,"caption":row["text"]}));
                    }
                }
            }
            "export" if self.chat!=0 && self.chat==n(&c["chat"]) && self.foreground => {
                self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,
                    "@extra":["saveCheck",self.media_token,id,c["file"],c["ticket"]]}));
            }
            "stories" => {
                self.dirty_stories=true;
                self.send(json!({"@type":"loadActiveStories","story_list":{"@type":"storyListMain"},"@extra":["quiet"]}));
            }
            "story" => {
                self.cancel_media();
                self.send(json!({"@type":"getStory","story_poster_chat_id":id,"story_id":c["story"],
                    "only_local":false,"@extra":["story",self.media_token]}));
            }
            "shown"|"hidden" if n(&c["story"])>0 => {
                self.send(json!({"@type":if cmd=="shown" {"openStory"}else{"closeStory"},
                    "story_poster_chat_id":c["chat"],"story_id":c["story"],"@extra":["quiet"]}));
            }
            "shown" if n(&c["message"])!=0 && self.chat==n(&c["chat"]) => {
                self.send(json!({"@type":"openMessageContent","chat_id":self.chat,"message_id":c["message"],"@extra":["quiet"]}));
            }
            "cancel" => self.cancel_media(),
            "musicLoad" | "musicStop" | "musicShown" => self.music_command(c),
            "adSeen" if self.valid_ad(c) => self.send(json!({"@type":"viewMessages","chat_id":self.chat,
                "message_ids":[id],"source":{"@type":"messageSourceChatHistory"},"force_read":false,"@extra":["quiet"]})),
            "adClick" if self.valid_ad(c) => self.send(json!({"@type":"clickChatSponsoredMessage",
                "chat_id":self.chat,"message_id":id,"is_media_click":c["media"]==true,"from_fullscreen":false,"@extra":["quiet"]})),
            _ => {}
        }
    }
}
#[cfg(test)]
mod markdown_contract_tests {
    use super::*;

    #[test]
    fn edit_rejection_error_and_success() {
        let mut engine = Engine::default();
        engine.command(&json!({"cmd":"edit","chat":5,"id":7,"text":"x","token":1}));
        assert_eq!(
            engine.events.pop().unwrap(),
            json!({"event":"sent","chat":5,"token":1,"ok":false})
        );
        engine.auth = "Ready".into();
        engine.chat = 5;
        engine
            .history
            .rows
            .insert(7, json!({"id":7,"text":"old","ephemeral":false}));
        engine.command(&json!({"cmd":"edit","chat":5,"id":7,"text":"**new**","token":2}));
        let request = engine.requests.pop().unwrap();
        assert_eq!(ty(&request), "editMessageText");
        assert_eq!(request["input_message_content"]["text"]["text"], "new");
        engine.update(
            &json!({"@type":"error","code":400,"message":"bad", "@extra":request["@extra"]}),
        );
        assert!(engine
            .events
            .iter()
            .any(|e| e["event"] == "sent" && e["token"] == 2 && e["ok"] == false));
        engine.command(&json!({"cmd":"edit","chat":5,"id":7,"text":"new","token":3}));
        let extra = engine.requests.pop().unwrap()["@extra"].clone();
        engine.update(&json!({"@type":"message","id":7,"chat_id":5,"content":{"@type":"messageText","text":{"text":"new"}},"@extra":extra}));
        assert_eq!(engine.history.rows[&7]["text"], "new");
        assert!(engine
            .events
            .iter()
            .any(|e| e["event"] == "sent" && e["token"] == 3 && e["ok"] == true));
    }

    #[test]
    fn caption_entities_and_secret_quote() {
        let mut engine = Engine {
            auth: "Ready".into(),
            chat: 5,
            ..Engine::default()
        };
        engine.chats.insert(5, json!({"secret":1}));
        engine.command(&json!({"cmd":"photo","chat":5,"file":"x","caption":"**hi**"}));
        let req = engine.requests.pop().unwrap();
        assert_eq!(req["input_message_content"]["caption"]["text"], "hi");
        assert_eq!(
            req["input_message_content"]["caption"]["entities"][0]["type"]["@type"],
            "textEntityTypeBold"
        );
        engine.command(&json!({"cmd":"text","chat":5,"text":"> quote","token":1}));
        let req = engine.requests.pop().unwrap();
        assert_eq!(req["input_message_content"]["text"]["text"], "> quote");
        let row = crate::model::message(
            &json!({"content":{"@type":"messagePhoto","caption":{"text":"😀 caption","entities":[{"offset":3,"length":7,"type":{"@type":"textEntityTypeBold"}}]}}}),
            "",
        );
        assert_eq!(row["entities"][0]["offset"], 8);
    }
}
