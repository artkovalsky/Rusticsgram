use super::*;
use std::collections::VecDeque;

const TYPES: [&str; 4] = ["photo", "video", "audio", "document"];
const MIB: i64 = 1024 * 1024;

#[derive(Default, PartialEq)]
struct Profile {
    wifi: bool,
    enabled: [bool; 4],
    limit: i64,
}

impl Profile {
    fn parse(c: &V) -> Self {
        let wifi = match s(&c["network"]) {
            "wifi" => true,
            "mobile" => false,
            _ => return Self::default(),
        };
        let limit = n(&c["maxBytes"]);
        if ![MIB, 5 * MIB, 10 * MIB].contains(&limit) {
            return Self::default();
        }
        let types = array(&c["types"]);
        let enabled = TYPES.map(|kind| types.iter().any(|v| v == kind));
        Self {
            wifi,
            enabled,
            limit,
        }
    }

    fn file(&self, row: &V) -> Option<i64> {
        let media = &row["media"];
        let file = n(&media["file"]);
        if file <= 0
            || media["manualOnly"] == true
            || !(1..=self.limit).contains(&n(&media["size"]))
            || row["autoDownload"] != true
            || row["spoiler"] == true
            || row["out"] == true
            || row["pending"] == true
            || row["ephemeral"] == true
            || row["timed"] == true
        {
            return None;
        }
        let kind = match s(&media["kind"]) {
            "gif" | "gifVideo" | "videoNote" => "video",
            "voice" => "audio",
            kind => kind,
        };
        let index = TYPES.iter().position(|t| *t == kind)?;
        self.enabled[index].then_some(file)
    }
}

#[derive(Default)]
pub(super) struct AutoDownload {
    profile: Profile,
    visible: Vec<i64>,
    active: HashMap<i64, u64>,
    recent: VecDeque<i64>,
    serial: u64,
}

impl AutoDownload {
    // TDLib has a single download per file. Once the viewer or player takes
    // over, cancelling our old low-priority request would cancel theirs too.
    pub(super) fn take_over(&mut self, file: i64) {
        if self.active.remove(&file).is_some() {
            self.remember(file);
        }
    }

    fn remember(&mut self, file: i64) {
        if self.recent.len() >= 64 {
            self.recent.pop_front();
        }
        self.recent.push_back(file);
    }
}

impl Engine {
    pub(super) fn set_auto_download(&mut self, c: &V) {
        let profile = if self.foreground && self.auth == "Ready" {
            Profile::parse(c)
        } else {
            Profile::default()
        };
        if self.auto.profile != profile {
            self.cancel_auto_except(&[]);
            self.auto.profile = profile;
            self.prefetch();
        }
    }

    pub(super) fn auto_visible(&mut self, c: &V) {
        if c["generation"] != self.generation || n(&c["topic"]) != self.topic_id() {
            return;
        }
        self.auto.visible = array(&c["ids"]).iter().take(64).map(n).collect();
        self.prefetch();
    }

    fn cancel_auto_except(&mut self, keep: &[i64]) {
        let cancel: Vec<_> = self
            .auto
            .active
            .keys()
            .copied()
            .filter(|f| !keep.contains(f))
            .collect();
        for file in cancel {
            self.auto.active.remove(&file);
            self.send(json!({"@type":"cancelDownloadFile","file_id":file,"only_if_pending":false,"@extra":["quiet"]}));
        }
    }

    pub(super) fn clear_auto_visible(&mut self) {
        self.auto.visible.clear();
        self.auto.recent.clear();
        self.cancel_auto_except(&[]);
    }

    pub(super) fn reset_auto_profile(&mut self) {
        self.auto.profile = Profile::default();
    }

    pub(super) fn prefetch(&mut self) {
        let mut files = Vec::new();
        if self.auto.profile.limit > 0
            && self.foreground
            && self.auth == "Ready"
            && self.chat != 0
            && self.export_allowed()
            && n(&self.chats[&self.chat]["timer"]) == 0
        {
            for id in &self.auto.visible {
                let Some(row) = self.history.rows.get(id) else {
                    continue;
                };
                let Some(file) = self.auto.profile.file(row) else {
                    continue;
                };
                if file != self.download
                    && !self.music.downloading(file)
                    && !self.auto.recent.contains(&file)
                    && !files.contains(&file)
                {
                    files.push(file);
                }
            }
        }
        self.cancel_auto_except(&files);
        for file in files {
            if self.auto.active.len() >= 2 {
                break;
            }
            if self.auto.active.contains_key(&file) {
                continue;
            }
            self.auto.serial += 1;
            self.auto.active.insert(file, self.auto.serial);
            self.send(json!({"@type":"downloadFile","file_id":file,"priority":1,"offset":0,
                "limit":self.auto.profile.limit,"synchronous":true,"@extra":["autoFile",file,self.auto.serial]}));
        }
    }

    pub(super) fn auto_response(&mut self, extra: &V) {
        let file = n(&extra[1]);
        if self
            .auto
            .active
            .get(&file)
            .is_some_and(|&serial| extra[2] == serial)
        {
            self.auto.active.remove(&file);
            self.auto.remember(file);
            self.prefetch();
        }
    }
}
