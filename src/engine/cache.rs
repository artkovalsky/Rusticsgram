use super::*;

// Only these groups can be selected. Secret, self-destructing, secure and
// unfamiliar file types are counted in the read-only remainder.
const GROUPS: &[(&str, &[&str])] = &[
    ("photo", &["fileTypePhoto", "fileTypeLivePhotoVideo"]),
    ("video", &["fileTypeVideo"]),
    ("gif", &["fileTypeAnimation"]),
    ("audio", &["fileTypeAudio"]),
    ("voice", &["fileTypeVoiceNote"]),
    ("round", &["fileTypeVideoNote"]),
    ("document", &["fileTypeDocument"]),
    ("sticker", &["fileTypeSticker"]),
    ("preview", &["fileTypeThumbnail", "fileTypeProfilePhoto"]),
    ("story", &["fileTypePhotoStory", "fileTypeVideoStory"]),
];
const SIZE: &str = "storage_max_files_size";
const AGE: &str = "storage_max_time_from_last_access";

#[derive(Default)]
pub(super) struct Cache {
    token: i64,
    snapshot: u64,
    stats: V,
    size: Option<i64>,
    age: Option<i64>,
    writing: bool,
}

fn usage(u: &V) -> V {
    let mut items = json!({});
    let mut remainder = n(&u["size"]).max(0);
    let mut files = n(&u["count"]).max(0);
    for chat in array(&u["by_chat"]) {
        for stat in array(&chat["by_file_type"]) {
            let Some((kind, _)) = GROUPS
                .iter()
                .find(|(_, types)| types.contains(&ty(&stat["file_type"])))
            else {
                continue;
            };
            let bytes = n(&stat["size"]).clamp(0, remainder);
            let count = n(&stat["count"]).clamp(0, files);
            if bytes > 0 || count > 0 {
                let item = &mut items[*kind];
                *item = json!({"bytes":n(&item["bytes"])+bytes, "count":n(&item["count"])+count});
                remainder -= bytes;
                files -= count;
            }
        }
    }
    if remainder > 0 || files > 0 {
        items["other"] = json!({"bytes":remainder,"count":files});
    }
    json!({"total":n(&u["size"]).max(0), "items":items})
}

impl Engine {
    pub(super) fn close_cache(&mut self) {
        self.cache.token = 0;
    }

    fn read_cache(&mut self) {
        self.cache.snapshot += 1;
        let serial = self.cache.snapshot;
        self.cache.stats = V::Null;
        self.cache.size = None;
        self.cache.age = None;
        self.send(json!({"@type":"getStorageStatistics","chat_limit":0,"@extra":["cacheRead",serial,"stats"]}));
        for (field, name) in [("size", SIZE), ("age", AGE)] {
            self.send(json!({"@type":"getOption","name":name,"@extra":["cacheRead",serial,field]}));
        }
    }

    pub(super) fn cache_command(&mut self, c: &V) {
        let token = n(&c["token"]);
        if token <= 0 || !self.foreground || self.auth != "Ready" || self.chat != 0 {
            return;
        }
        match s(&c["cmd"]) {
            "cacheClose" if token == self.cache.token => self.close_cache(),
            "cacheOpen" => {
                self.cache.token = token;
                // Starting a new storage scan can interrupt optimizeStorage.
                // Finish any outstanding write before reading for the new panel.
                if !self.cache.writing {
                    self.read_cache();
                }
            }
            "cacheClear" if self.current_cache(c) && c["confirmed"] == true => self.clear_cache(c),
            "cacheLimit" if self.current_cache(c) => self.cache_limit(c),
            _ => {}
        }
    }

    fn current_cache(&self, c: &V) -> bool {
        let current = &self.cache;
        !current.writing
            && current.token == n(&c["token"])
            && c["snapshot"] == current.snapshot
            && current.size.is_some()
            && current.age.is_some()
            && !current.stats.is_null()
    }

    fn write_cache(&mut self, mut req: V, field: &str, value: i64) {
        self.cache.writing = true;
        self.cache.snapshot += 1;
        req["@extra"] = json!([
            "cacheWrite",
            self.cache.snapshot,
            self.cache.token,
            field,
            value
        ]);
        self.send(req);
    }

    fn clear_cache(&mut self, c: &V) {
        let mut types = Vec::new();
        let selected = array(&c["types"]);
        // An empty filter would tell TDLib to clear *all* default categories.
        if selected.is_empty() || selected.len() > GROUPS.len() {
            return;
        }
        for (i, kind) in selected.iter().enumerate() {
            let Some((key, names)) = GROUPS.iter().find(|(key, _)| kind == key) else {
                return;
            };
            if selected[..i].contains(kind) || self.cache.stats["items"][*key].is_null() {
                return;
            }
            types.extend(names.iter().map(|name| json!({"@type":name})));
        }
        if self.download != 0
            || self.music.has_session()
            || !self.uploads.is_empty()
            || !self.story_uploads.is_empty()
            || self.albums.waiting()
            || self.scheduling_upload()
        {
            return self.cache_error("Дождитесь окончания передачи файлов и остановите аудиоплеер");
        }
        self.write_cache(
            json!({"@type":"optimizeStorage","size":0,"ttl":0,"count":0,
            "immunity_delay":0,"file_types":types,"chat_ids":[],"exclude_chat_ids":[],
            "return_deleted_file_statistics":false,"chat_limit":0}),
            "clear",
            0,
        );
    }

    fn cache_limit(&mut self, c: &V) {
        let Some(value) = c["value"].as_i64() else {
            return;
        };
        let field = s(&c["field"]);
        // The optimizer's size option is in KiB, unlike optimizeStorage.size (bytes).
        let name = match (field, value) {
            ("size", 0 | 262144 | 524288 | 1048576 | 2097152) => SIZE,
            ("age", 0 | 86400 | 259200 | 604800 | 2592000) => AGE,
            _ => return,
        };
        let option = if value == 0 {
            json!({"@type":"optionValueEmpty"})
        } else {
            json!({"@type":"optionValueInteger","value":value})
        };
        self.write_cache(
            json!({"@type":"setOption","name":name,"value":option}),
            field,
            value,
        );
    }

    fn cache_error(&mut self, text: &str) {
        self.events
            .push(json!({"event":"cacheError","token":self.cache.token,"text":text}));
        self.close_cache();
    }

    fn emit_cache(&mut self) {
        let c = &self.cache;
        if !c.stats.is_null() && c.size.is_some() && c.age.is_some() {
            self.events.push(
                json!({"event":"cache","token":c.token,"snapshot":c.snapshot,
                "size":c.size,"age":c.age,"total":c.stats["total"],"items":c.stats["items"]}),
            );
        }
    }

    pub(super) fn cache_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        if extra[1] != self.cache.snapshot {
            return;
        }
        if extra[0] == "cacheWrite" {
            if !std::mem::take(&mut self.cache.writing) || self.cache.token == 0 {
                return;
            }
            if extra[2] != self.cache.token {
                return self.read_cache();
            }
            match (s(&extra[3]), ty(u)) {
                ("clear", "storageStatistics") => self.cache.stats = usage(u),
                ("size", "ok") => self.cache.size = Some(n(&extra[4])),
                ("age", "ok") => self.cache.age = Some(n(&extra[4])),
                ("clear", _) => return self.cache_error("Не удалось очистить кэш"),
                _ => return self.cache_error("Не удалось сохранить лимит"),
            }
            return self.emit_cache();
        }
        if self.cache.token == 0 || self.cache.writing {
            return;
        }
        match (s(&extra[2]), ty(u)) {
            ("stats", "storageStatistics") => self.cache.stats = usage(u),
            (field @ ("size" | "age"), "optionValueInteger" | "optionValueEmpty") => {
                let value = Some(n(&u["value"]).max(0));
                if field == "size" {
                    self.cache.size = value;
                } else {
                    self.cache.age = value;
                }
            }
            _ => return self.cache_error("Не удалось получить данные о кэше"),
        }
        self.emit_cache();
    }
}
