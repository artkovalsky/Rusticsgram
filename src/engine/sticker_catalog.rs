use super::*;

#[derive(Default)]
pub(super) struct Catalog {
    serial: u64,
    pending: Option<Pending>,
    offline: bool,
    known: std::collections::HashSet<i64>,
    preview: Option<(i64, bool)>,
    assets: HashMap<i64, i64>,
}

struct Pending {
    serial: u64,
    token: i64,
    chat: i64,
    generation: u64,
    topic: i64,
    action: String,
    kind: String,
    set: i64,
    install: bool,
    asset: i64,
    query: String,
    global: Option<Vec<V>>,
}

impl Catalog {
    pub(super) fn clear(&mut self) {
        self.pending = None;
        self.known.clear();
        self.preview = None;
        self.assets.clear();
    }
}

fn sticker_type(kind: &str) -> Option<V> {
    match kind {
        "regular" => Some(json!({"@type":"stickerTypeRegular"})),
        "emoji" => Some(json!({"@type":"stickerTypeCustomEmoji"})),
        _ => None,
    }
}

fn catalog_items(u: &V, kind: &str) -> Vec<V> {
    let expected = if kind == "emoji" {
        "stickerTypeCustomEmoji"
    } else {
        "stickerTypeRegular"
    };
    array(&u["sets"])
        .iter()
        .filter(|set| ty(&set["sticker_type"]) == expected && n(&set["id"]) != 0)
        .map(|set| {
            json!({"id":n(&set["id"]).to_string(),"title":clip(s(&set["title"]),96),
        "installed":set["is_installed"] == true,"archived":set["is_archived"] == true})
        })
        .collect()
}

impl Engine {
    pub(super) fn catalog_sticker_send_allowed(&self, c: &V) -> bool {
        self.foreground
            && !self.network_paused
            && !self.sticker_catalog.offline
            && c["generation"] == self.generation
            && self.chats.get(&self.chat).is_some_and(|chat| {
                let secret = n(&chat["secret"]);
                chat["write"] != false
                    && chat["channel"] != true
                    && (secret == 0
                        || self
                            .secret
                            .get(&secret)
                            .is_some_and(|(state, _)| state == "secretChatStateReady"))
                    && (secret != 0
                        || !array(&chat["deniedMedia"])
                            .iter()
                            .any(|permission| permission == "can_send_other_messages"))
            })
    }

    fn cancel_catalog_asset(&mut self) {
        let Some(p) = self
            .sticker_catalog
            .pending
            .as_ref()
            .filter(|p| p.action == "asset")
        else {
            return;
        };
        let serial = p.serial;
        if let Some(index) = self
            .file_consumers
            .iter()
            .position(|(_, extra)| extra[0] == "stickerCatalog" && extra[1] == serial)
        {
            let (file, _) = self.file_consumers.swap_remove(index);
            self.cancel_unused_download(file);
        }
    }

    pub(super) fn clear_sticker_catalog(&mut self) {
        self.cancel_catalog_asset();
        self.sticker_catalog.clear();
    }

    fn catalog_offline_event(&mut self, p: Pending) {
        self.events.push(
            json!({"event":"stickerCatalog","action":p.action,"kind":p.kind,
            "token":p.token,"chat":p.chat,"generation":p.generation,"topic":p.topic,
            "ok":false,"offline":true}),
        );
    }

    pub(super) fn sticker_catalog_connection(&mut self, state: &str) {
        let offline = !matches!(state, "connectionStateReady" | "connectionStateUpdating");
        self.sticker_catalog.offline = offline;
        if offline {
            self.cancel_catalog_asset();
            if let Some(p) = self.sticker_catalog.pending.take() {
                self.catalog_offline_event(p);
            }
            self.clear_sticker_catalog();
        }
    }

    pub(super) fn sticker_catalog_command(&mut self, c: &V) {
        if self.auth != "Ready"
            || !self.foreground
            || self.chat == 0
            || self.checking_forum
            || n(&c["chat"]) != self.chat
            || c["generation"] != self.generation
            || n(&c["topic"]) != self.topic_id()
        {
            return;
        }
        let kind = s(&c["kind"]);
        let Some(sticker_type) = sticker_type(kind) else {
            return;
        };
        let action = s(&c["action"]);
        let retry = |engine: &mut Engine| {
            engine
                .events
                .push(json!({"event":"stickerCatalog","action":action,"kind":kind,
                "token":c["token"],"chat":engine.chat,"generation":engine.generation,
                "topic":engine.topic_id(),"ok":false}));
        };
        if self.sticker_catalog.offline || self.network_paused {
            self.catalog_offline_event(Pending {
                serial: 0,
                token: n(&c["token"]),
                chat: self.chat,
                generation: self.generation,
                topic: self.topic_id(),
                action: action.into(),
                kind: kind.into(),
                set: 0,
                install: false,
                asset: 0,
                query: String::new(),
                global: None,
            });
            return;
        }
        if self
            .sticker_catalog
            .pending
            .as_ref()
            .is_some_and(|p| p.action == "change")
        {
            retry(self);
            return;
        }
        let set = n(&c["set"]);
        let install = c["install"] == true;
        let asset = if action == "asset" {
            if !self
                .sticker_catalog
                .preview
                .is_some_and(|(id, _)| id == set)
            {
                return;
            }
            self.sticker_catalog
                .assets
                .get(&n(&c["file"]))
                .copied()
                .unwrap_or_default()
        } else {
            0
        };
        let request = match action {
            "installed" => json!({"@type":"getInstalledStickerSets","sticker_type":sticker_type}),
            "search" => {
                let query = s(&c["query"]).trim();
                if query.is_empty() || query.chars().count() > 64 {
                    return;
                }
                json!({"@type":"searchStickerSets","sticker_type":sticker_type,"query":query})
            }
            "trending" => {
                let offset = n(&c["offset"]);
                if !(0..=100_000).contains(&offset) {
                    return;
                }
                json!({"@type":"getTrendingStickerSets","sticker_type":sticker_type,
                    "offset":offset,"limit":30})
            }
            "preview" if set != 0 && self.sticker_catalog.known.contains(&set) => {
                self.sticker_catalog.preview = None;
                self.sticker_catalog.assets.clear();
                json!({"@type":"getStickerSet","set_id":set.to_string()})
            }
            "asset" if asset > 0 => json!({"@type":"downloadFile","file_id":asset,
                "priority":3,"offset":0,"limit":STICKER_LIMIT,"synchronous":true}),
            "change"
                if c["confirmed"] == true
                    && self
                        .sticker_catalog
                        .preview
                        .is_some_and(|(id, installed)| id == set && installed != install) =>
            {
                json!({"@type":"changeStickerSet","set_id":set.to_string(),
                    "is_installed":install,"is_archived":false})
            }
            // A reconnect invalidates the previously displayed list and preview.
            // Let the still-open dialog offer a refresh instead of waiting forever.
            "preview" | "change" => return retry(self),
            _ => return,
        };
        if matches!(action, "installed" | "search" | "trending") {
            self.sticker_catalog.known.clear();
            self.sticker_catalog.preview = None;
            self.sticker_catalog.assets.clear();
        }
        self.cancel_catalog_asset();
        self.sticker_catalog.serial += 1;
        let serial = self.sticker_catalog.serial;
        self.sticker_catalog.pending = Some(Pending {
            serial,
            token: n(&c["token"]),
            chat: self.chat,
            generation: self.generation,
            topic: self.topic_id(),
            action: action.into(),
            kind: kind.into(),
            set,
            install,
            asset,
            query: s(&c["query"]).trim().into(),
            global: None,
        });
        let mut request = request;
        request["@extra"] = json!(["stickerCatalog", serial]);
        self.send(request);
    }

    pub(super) fn sticker_catalog_response(&mut self, u: &V) {
        let serial = u["@extra"][1].as_u64().unwrap_or_default();
        if !self
            .sticker_catalog
            .pending
            .as_ref()
            .is_some_and(|p| p.serial == serial)
        {
            return;
        }
        let mut p = self.sticker_catalog.pending.take().unwrap();
        if self.auth != "Ready"
            || !self.foreground
            || self.sticker_catalog.offline
            || self.network_paused
            || self.chat != p.chat
            || self.generation != p.generation
            || self.topic_id() != p.topic
        {
            return;
        }
        // Server search excludes installed sets. Merge a second, local search into
        // the same user request and discard either response if the query changed.
        if p.action == "search" && p.global.is_none() && ty(u) == "stickerSets" {
            p.global = Some(catalog_items(u, &p.kind));
            self.sticker_catalog.serial += 1;
            p.serial = self.sticker_catalog.serial;
            let request = json!({"@type":"searchInstalledStickerSets",
                "sticker_type":sticker_type(&p.kind).unwrap(),"query":p.query,"limit":100,
                "@extra":["stickerCatalog",p.serial]});
            self.sticker_catalog.pending = Some(p);
            self.send(request);
            return;
        }
        if p.action == "asset" {
            let path = if ty(u) == "file"
                && n(&u["id"]) == p.asset
                && n(&u["size"]) <= STICKER_LIMIT
                && n(&u["expected_size"]) <= STICKER_LIMIT
                && u["local"]["is_downloading_completed"] == true
            {
                s(&u["local"]["path"])
            } else {
                ""
            };
            self.events.push(
                json!({"event":"stickerCatalog","action":p.action,"kind":p.kind,
                "token":p.token,"chat":p.chat,"generation":p.generation,"topic":p.topic,
                "ok":!path.is_empty(),"path":path}),
            );
            return;
        }
        if p.action == "preview" {
            let expected = if p.kind == "emoji" {
                "stickerTypeCustomEmoji"
            } else {
                "stickerTypeRegular"
            };
            let ok =
                ty(u) == "stickerSet" && n(&u["id"]) == p.set && ty(&u["sticker_type"]) == expected;
            if ok {
                self.sticker_catalog.preview = Some((p.set, u["is_installed"] == true));
                self.sticker_catalog.assets = array(&u["stickers"])
                    .iter()
                    .take(250)
                    .filter_map(|st| {
                        let file = n(&st["sticker"]["id"]);
                        let thumb = &st["thumbnail"];
                        let thumb_type = ty(&thumb["format"]);
                        let source = if matches!(
                            thumb_type,
                            "thumbnailFormatJpeg" | "thumbnailFormatPng" | "thumbnailFormatWebp"
                        ) {
                            &thumb["file"]
                        } else if ty(&st["format"]) == "stickerFormatWebp" {
                            &st["sticker"]
                        } else {
                            return None;
                        };
                        let id = n(&source["id"]);
                        (file > 0
                            && id > 0
                            && n(&source["size"]) <= STICKER_LIMIT
                            && n(&source["expected_size"]) <= STICKER_LIMIT)
                            .then_some((file, id))
                    })
                    .collect();
            }
            let items: Vec<_> = if ok {
                array(&u["stickers"]).iter().take(250).map(|st|
                json!({"file":n(&st["sticker"]["id"]),"width":st["width"],"height":st["height"],
                    "emoji":s(&st["emoji"]),"customId":if n(&st["full_type"]["custom_emoji_id"]) != 0 {
                        n(&st["full_type"]["custom_emoji_id"]).to_string()
                    } else { String::new() },
                    "animated":ty(&st["format"]) != "stickerFormatWebp",
                    "thumbnail":n(&st["thumbnail"]["file"]["id"])})).collect()
            } else {
                Vec::new()
            };
            self.events.push(
                json!({"event":"stickerCatalog","action":p.action,"kind":p.kind,
                "token":p.token,"chat":p.chat,"generation":p.generation,"topic":p.topic,
                "ok":ok,"set":{"id":p.set.to_string(),"title":clip(s(&u["title"]),96),
                    "installed":u["is_installed"] == true,"archived":u["is_archived"] == true},
                "items":items}),
            );
            return;
        }
        if p.action == "change" {
            let ok = ty(u) == "ok";
            let installed = if ok {
                p.install
            } else {
                self.sticker_catalog
                    .preview
                    .is_some_and(|(id, installed)| id == p.set && installed)
            };
            if ok {
                self.sticker_catalog.preview = Some((p.set, p.install));
            }
            self.events.push(
                json!({"event":"stickerCatalog","action":p.action,"kind":p.kind,
                "token":p.token,"chat":p.chat,"generation":p.generation,"topic":p.topic,
                "ok":ok,"set":{"id":p.set.to_string(),"installed":installed}}),
            );
            return;
        }
        let mut items = catalog_items(u, &p.kind);
        if let Some(global) = p.global.take() {
            let mut ids = std::collections::HashSet::new();
            items.extend(global);
            items.retain(|item| ids.insert(n(&item["id"])));
        }
        let ok = matches!(
            (p.action.as_str(), ty(u)),
            ("trending", "trendingStickerSets") | ("installed" | "search", "stickerSets")
        );
        if ok {
            self.sticker_catalog.known = items.iter().map(|item| n(&item["id"])).collect();
        }
        self.events.push(
            json!({"event":"stickerCatalog","action":p.action,"kind":p.kind,
            "token":p.token,"chat":p.chat,"generation":p.generation,"topic":p.topic,
            "ok":ok,"items":items,"total":n(&u["total_count"])}),
        );
    }
}
