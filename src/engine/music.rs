use super::*;

const LIMIT: i64 = 64 * 1024 * 1024;

#[derive(Default, PartialEq, Eq)]
enum Stage {
    #[default]
    Idle,
    Checking,
    Downloading,
    Ready,
    Playing,
}

#[derive(Default)]
pub(super) struct Music {
    session: u64,
    chat: i64,
    files: HashMap<i64, i64>,
    token: u64,
    current: i64,
    pending_caption: Option<String>,
    stage: Stage,
}

impl Music {
    pub(super) fn downloading(&self, file: i64) -> bool {
        self.stage == Stage::Downloading && self.files.get(&self.current) == Some(&file)
    }

    pub(super) fn has_session(&self) -> bool {
        !self.files.is_empty()
    }

    pub(super) fn busy(&self) -> bool {
        matches!(self.stage, Stage::Checking | Stage::Downloading)
    }
}

fn caption(content: &V) -> String {
    if has_spoiler(&content["caption"]) {
        String::new()
    } else {
        clip(s(&content["caption"]["text"]), 4096)
    }
}

fn playable(row: &V) -> bool {
    row["media"]["kind"] == "audio"
        && row["backgroundAudio"] == true
        && row["ephemeral"] != true
        && row["timed"] != true
        && row["pending"] != true
        && n(&row["media"]["file"]) > 0
        && n(&row["media"]["size"]) <= LIMIT
}

impl Engine {
    fn cancel_music_load(&mut self) {
        if self.music.stage == Stage::Downloading {
            if let Some(file) = self.music.files.get(&self.music.current) {
                self.send(json!({"@type":"cancelDownloadFile","file_id":file,
                    "only_if_pending":false,"@extra":["quiet"]}));
            }
        }
        self.music.pending_caption = None;
        self.music.stage = Stage::Idle;
    }

    pub(super) fn stop_music(&mut self) {
        self.cancel_music_load();
        self.music.files.clear();
        self.music.chat = 0;
        self.music.current = 0;
    }

    pub(super) fn start_music(&mut self, message: i64) -> bool {
        if !self.export_allowed() || !self.history.rows.get(&message).is_some_and(playable) {
            return false;
        }
        // Only snapshot the permitted file identities across navigation.
        self.cancel_music_load();
        self.music.session += 1;
        self.music.chat = self.chat;
        self.music.current = message;
        self.music.token = 0;
        self.music.files.clear();
        let mut tracks = Vec::new();
        let mut index = 0;
        for (&id, row) in &self.history.rows {
            if !playable(row) {
                continue;
            }
            if id == message {
                index = tracks.len();
            }
            let media = &row["media"];
            self.music.files.insert(id, n(&media["file"]));
            let title = s(&media["title"]);
            tracks.push(
                json!({"id":id,"title":if title.is_empty() {"Аудио"} else {title},
                "performer":s(&media["performer"])}),
            );
        }
        self.events.push(
            json!({"event":"musicQueue","chat":self.chat,"generation":self.generation,
            "session":self.music.session,"index":index,"tracks":tracks}),
        );
        true
    }

    pub(super) fn music_command(&mut self, c: &V) {
        if c["session"] != self.music.session {
            return;
        }
        if c["cmd"] == "musicStop" {
            self.stop_music();
            return;
        }
        let token = c["token"].as_u64().unwrap_or_default();
        if c["cmd"] == "musicShown" {
            if token == self.music.token && self.music.stage == Stage::Ready {
                self.music.stage = Stage::Playing;
                self.send(
                    json!({"@type":"openMessageContent","chat_id":self.music.chat,
                    "message_id":self.music.current,"@extra":["quiet"]}),
                );
            }
            return;
        }
        let id = n(&c["id"]);
        if token <= self.music.token || !self.music.files.contains_key(&id) {
            return;
        }
        self.cancel_music_load();
        self.music.current = id;
        self.music.token = token;
        self.music.stage = Stage::Checking;
        // A queue can outlive the chat. Keep the existing idle request so the
        // network is allowed to sleep again once the requested file arrives.
        let idle = self.idle_requested;
        self.resume_network();
        self.idle_requested = idle;
        self.send(
            json!({"@type":"getMessage","chat_id":self.music.chat,"message_id":id,
            "@extra":["musicCheck",self.music.session,token]}),
        );
    }

    pub(super) fn music_update(&mut self, u: &V) {
        let chat = self.music.chat;
        if chat == 0 || u["chat_id"] != chat {
            return;
        }
        let session = self.music.session;
        let mut removed = Vec::new();
        match ty(u) {
            "updateChatHasProtectedContent" if u["has_protected_content"] == true => {
                removed.push(self.music.current);
            }
            "updateDeleteMessages" if u["from_cache"] != true => {
                removed.extend(
                    array(&u["message_ids"])
                        .iter()
                        .map(n)
                        .filter(|id| self.music.files.contains_key(id)),
                );
            }
            "updateMessageContent" => {
                let id = n(&u["message_id"]);
                let content = &u["new_content"];
                if self.music.files.get(&id).is_some_and(|&file| {
                    ty(content) != "messageAudio"
                        || content["audio"]["audio"]["id"] != file
                        || content["is_secret"] == true
                }) {
                    removed.push(id);
                } else if id == self.music.current {
                    // A caption can be hidden or removed while the file is in flight.
                    match self.music.stage {
                        Stage::Checking | Stage::Downloading => {
                            self.music.pending_caption = Some(caption(content))
                        }
                        Stage::Ready | Stage::Playing => {
                            self.events.push(json!({"event":"musicCaption",
                            "session":session,"token":self.music.token,"caption":caption(content)}))
                        }
                        Stage::Idle => {}
                    }
                }
            }
            _ => return,
        }
        if removed.contains(&self.music.current) {
            self.stop_music();
            self.events
                .push(json!({"event":"musicStopped","session":session}));
        } else if !removed.is_empty() {
            for id in &removed {
                self.music.files.remove(id);
            }
            self.events
                .push(json!({"event":"musicRemoved","session":session,"ids":removed}));
        }
    }

    pub(super) fn music_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        let session = self.music.session;
        let token = self.music.token;
        if self.auth != "Ready" || extra[1] != session || extra[2] != token {
            return;
        }
        let Some(&file) = self.music.files.get(&self.music.current) else {
            return;
        };
        if extra[0] == "musicCheck" && self.music.stage == Stage::Checking {
            let content = &u["content"];
            let audio = &content["audio"]["audio"];
            if ty(u) == "message"
                && u["chat_id"] == self.music.chat
                && u["id"] == self.music.current
                && u["can_be_saved"] == true
                && u["self_destruct_type"].is_null()
                && u["ephemeral_content"].is_null()
                && u["sending_state"].is_null()
                && ty(content) == "messageAudio"
                && content["is_secret"] != true
                && audio["id"] == file
                && n(&audio["size"]).max(n(&audio["expected_size"])) <= LIMIT
            {
                self.music
                    .pending_caption
                    .get_or_insert_with(|| caption(content));
                self.music.stage = Stage::Downloading;
                self.send(json!({"@type":"downloadFile","file_id":file,"priority":24,
                    "limit":LIMIT,"offset":0,"synchronous":true,
                    "@extra":["musicFile",session,token]}));
                return;
            }
        } else if extra[0] == "musicFile" && self.music.stage == Stage::Downloading {
            if ty(u) == "file"
                && u["id"] == file
                && n(&u["size"]) <= LIMIT
                && u["local"]["is_downloading_completed"] == true
                && !s(&u["local"]["path"]).is_empty()
            {
                self.music.stage = Stage::Ready;
                self.events
                    .push(json!({"event":"musicFile","session":session,"token":token,
                    "path":u["local"]["path"],"caption":self.music.pending_caption.take().unwrap_or_default()}));
                return;
            }
        } else {
            return;
        }
        self.music.pending_caption = None;
        self.music.stage = Stage::Idle;
        self.events
            .push(json!({"event":"musicFile","session":session,"token":token,"path":""}));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(id: i64) -> V {
        json!({"@type":"message","chat_id":77,"id":id,"can_be_saved":true,
            "content":{"@type":"messageAudio","audio":{"title":format!("Трек {id}"),
                "audio":{"id":100+id,"size":150}},"caption":{"text":"Описание"}}})
    }

    fn queue() -> (Engine, u64) {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"write":true}));
        for id in 1..=3 {
            e.update(&json!({"@type":"updateNewMessage","message":track(id)}));
        }
        e.flush();
        e.command(&json!({"cmd":"media","playlist":true,"id":2,"chat":77,"generation":3}));
        let event = e.flush().pop().unwrap();
        (e, event["session"].as_u64().unwrap())
    }

    fn load(session: u64, token: u64, id: i64) -> V {
        json!({"cmd":"musicLoad","session":session,"token":token,"id":id})
    }

    #[test]
    fn music_check_fails_closed_and_reports_one_result_for_the_current_track() {
        for reason in [
            "denied",
            "wrong_chat",
            "wrong_message",
            "wrong_file",
            "too_large",
            "expired",
            "error",
            "pending",
        ] {
            let (mut e, session) = queue();
            e.command(&load(session, 1, 1));
            let check = e.requests.pop().unwrap();
            let mut msg = track(1);
            match reason {
                "denied" => msg["can_be_saved"] = json!(false),
                "wrong_chat" => msg["chat_id"] = json!(88),
                "wrong_message" => msg["id"] = json!(9),
                "wrong_file" => msg["content"]["audio"]["audio"]["id"] = json!(999),
                "too_large" => msg["content"]["audio"]["audio"]["expected_size"] = json!(LIMIT + 1),
                "expired" => msg["ephemeral_content"] = json!({}),
                "pending" => msg["sending_state"] = json!({}),
                _ => msg = json!({"@type":"error","code":404}),
            }
            msg["@extra"] = check["@extra"].clone();
            e.update(&msg);
            e.update(&msg);
            assert!(e.requests.is_empty(), "{reason}");
            assert_eq!(
                e.flush(),
                [json!({"event":"musicFile","session":session,"token":1,"path":""})],
                "{reason}"
            );
            assert!(!e.music.busy());
        }
    }

    #[test]
    fn music_prunes_future_tracks_and_discards_old_queue_commands() {
        let (mut e, session) = queue();
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[3],"from_cache":true}));
        assert!(e.music.files.contains_key(&3));
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[1,99],"is_permanent":true}));
        assert!(e
            .flush()
            .iter()
            .any(|r| r["event"] == "musicRemoved" && r["ids"] == json!([1])));
        e.requests.clear();
        e.command(&load(session, 1, 1));
        assert!(e.requests.is_empty());
        e.command(&load(session, 2, 2));
        let check = e.requests.pop().unwrap();
        e.command(&json!({"cmd":"media","playlist":true,"id":2,"chat":77,"generation":3}));
        let new_session = e.music.session;
        assert_ne!(session, new_session);
        e.command(&json!({"cmd":"musicStop","session":session}));
        let mut old = track(2);
        old["@extra"] = check["@extra"].clone();
        e.update(&old);
        assert!(e.requests.is_empty());
        e.command(&load(new_session, 1, 2));
        assert_eq!(ty(e.requests.last().unwrap()), "getMessage");
    }

    #[test]
    fn queued_tracks_without_a_title_have_a_label_and_spoiled_captions_stay_hidden() {
        let (mut e, session) = queue();
        e.history.rows.get_mut(&1).unwrap()["media"]["title"] = json!("");
        e.command(&json!({"cmd":"media","playlist":true,"id":1,"chat":77,"generation":3}));
        let event = e.flush().pop().unwrap();
        assert_eq!(event["tracks"][0]["title"], "Аудио");
        assert_ne!(e.music.session, session);
        e.command(&load(e.music.session, 1, 1));
        let mut msg = track(1);
        msg["content"]["caption"]["entities"] =
            json!([{"offset":0,"length":8,"type":{"@type":"textEntityTypeSpoiler"}}]);
        msg["@extra"] = e.requests.pop().unwrap()["@extra"].clone();
        e.update(&msg);
        let download = e.requests.pop().unwrap();
        assert!(!download.to_string().contains("Описание"));
        e.update(
            &json!({"@type":"file","@extra":download["@extra"],"id":101,"size":150,
            "local":{"is_downloading_completed":true,"path":"/private/1"}}),
        );
        assert_eq!(e.flush().pop().unwrap()["caption"], "");
    }

    #[test]
    fn caption_edited_to_a_spoiler_cannot_escape_through_an_older_download() {
        let (mut e, session) = queue();
        e.command(&load(session, 1, 1));
        let mut msg = track(1);
        msg["@extra"] = e.requests.pop().unwrap()["@extra"].clone();
        e.update(&msg);
        let download = e.requests.pop().unwrap();
        msg["content"]["caption"]["entities"] =
            json!([{"offset":0,"length":8,"type":{"@type":"textEntityTypeSpoiler"}}]);
        e.update(&json!({"@type":"updateMessageContent","chat_id":77,"message_id":1,"new_content":msg["content"]}));
        e.update(
            &json!({"@type":"file","@extra":download["@extra"],"id":101,"size":150,
            "local":{"is_downloading_completed":true,"path":"/private/1"}}),
        );
        let file = e
            .flush()
            .into_iter()
            .find(|r| r["event"] == "musicFile")
            .unwrap();
        assert_eq!(file["caption"], "");
        assert!(!download.to_string().contains("Описание"));
        e.chat = 88;
        msg["content"]["caption"] = json!({"text":"Обновлено"});
        e.update(&json!({"@type":"updateMessageContent","chat_id":77,"message_id":1,"new_content":msg["content"]}));
        let change = e.flush().pop().unwrap();
        assert_eq!(
            change,
            json!({"event":"musicCaption","session":session,"token":1,"caption":"Обновлено"})
        );
    }

    #[test]
    fn music_opens_content_only_once_after_the_current_file_has_started() {
        let (mut e, session) = queue();
        e.command(&load(session, 1, 1));
        let mut msg = track(1);
        msg["@extra"] = e.requests.pop().unwrap()["@extra"].clone();
        e.update(&msg);
        let download = e.requests.pop().unwrap();
        let shown = json!({"cmd":"musicShown","session":session,"token":1});
        e.command(&shown);
        assert!(e.requests.is_empty());
        e.chat = 88;
        e.foreground = false;
        e.update(
            &json!({"@type":"file","@extra":download["@extra"],"id":101,"size":150,
            "local":{"is_downloading_completed":true,"path":"/private/1"}}),
        );
        e.command(&json!({"cmd":"musicShown","session":session,"token":2}));
        assert!(e.requests.is_empty());
        e.command(&shown);
        e.command(&shown);
        assert_eq!(e.requests.len(), 1);
        assert_eq!(ty(&e.requests[0]), "openMessageContent");
        assert_eq!(e.requests[0]["chat_id"], 77);
        assert_eq!(e.requests[0]["message_id"], 1);
    }

    #[test]
    fn music_stops_when_protected_or_deleted_even_while_visiting_another_chat() {
        for update in [
            json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}),
            json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[3,2],"is_permanent":true}),
            json!({"@type":"updateMessageContent","chat_id":77,"message_id":2,
                "new_content":{"@type":"messageAudio","audio":{"audio":{"id":1000}}}}),
        ] {
            let (mut e, session) = queue();
            e.command(&load(session, 1, 2));
            let mut first = track(2);
            first["@extra"] = e.requests.pop().unwrap()["@extra"].clone();
            e.update(&first);
            let file = e.requests.pop().unwrap();
            e.chat = 88;
            e.foreground = false;
            e.update(&update);
            e.update(
                &json!({"@type":"file","@extra":file["@extra"],"id":102,"size":150,
                "local":{"is_downloading_completed":true,"path":"/private/2"}}),
            );
            let events = e.flush();
            assert!(
                events
                    .iter()
                    .any(|r| r["event"] == "musicStopped" && r["session"] == session),
                "{update}"
            );
            assert!(!events.iter().any(|r| r["event"] == "musicFile"));
            assert_eq!(ty(e.requests.last().unwrap()), "cancelDownloadFile");
            e.requests.clear();
            e.command(&load(session, 2, 1));
            assert!(e.requests.is_empty());
        }
    }

    #[test]
    fn skipping_and_stopping_cancel_only_the_matching_download_and_reject_late_results() {
        let (mut e, session) = queue();
        e.command(&load(session, 1, 1));
        let mut first = track(1);
        first["@extra"] = e.requests.pop().unwrap()["@extra"].clone();
        e.update(&first);
        let download = e.requests.pop().unwrap();
        e.command(&load(session, 2, 2));
        assert_eq!(ty(&e.requests[0]), "cancelDownloadFile");
        assert_eq!(e.requests[0]["file_id"], 101);
        assert_eq!(e.requests[1]["message_id"], 2);
        let check = e.requests.pop().unwrap();
        e.requests.clear();
        e.command(&load(session, 1, 1));
        e.command(&load(session + 1, 4, 2));
        e.command(&load(session, 3, 200));
        assert!(e.requests.is_empty());
        e.update(
            &json!({"@type":"file","@extra":download["@extra"],"id":101,"size":150,
            "local":{"is_downloading_completed":true,"path":"/private/1"}}),
        );
        assert!(e.flush().is_empty());
        e.command(&json!({"cmd":"musicStop","session":session}));
        let mut second = track(2);
        second["@extra"] = check["@extra"].clone();
        e.update(&second);
        e.command(&load(session, 4, 2));
        assert!(e.requests.is_empty() && e.flush().is_empty());
    }

    #[test]
    fn queue_rechecks_the_track_and_wakes_tdlib_for_one_background_download() {
        let (mut e, session) = queue();
        e.command(&json!({"cmd":"back"}));
        e.command(&json!({"cmd":"foreground","active":false}));
        e.command(&json!({"cmd":"idle"}));
        e.flush();
        assert!(e.network_paused);
        e.requests.clear();
        e.command(&load(session, 1, 3));
        assert!(!e.network_paused);
        let get = e.requests.pop().unwrap();
        assert_eq!(ty(&get), "getMessage");
        assert_eq!(get["chat_id"], 77);
        assert_eq!(get["message_id"], 3);
        let mut msg = track(3);
        msg["@extra"] = get["@extra"].clone();
        e.update(&msg);
        let download = e.requests.pop().unwrap();
        assert_eq!(ty(&download), "downloadFile");
        assert_eq!(download["file_id"], 103);
        assert_eq!(download["limit"], 64 * 1024 * 1024);
        e.command(&json!({"cmd":"idle"}));
        e.flush();
        assert!(
            !e.network_paused,
            "do not suspend TDLib in the middle of the file"
        );
        e.update(
            &json!({"@type":"file","@extra":download["@extra"],"id":103,"size":150,
            "local":{"is_downloading_completed":true,"path":"/private/3"}}),
        );
        let events = e.flush();
        assert_eq!(events.len(), 1);
        assert_eq!(events[0]["event"], "musicFile");
        assert_eq!(events[0]["path"], "/private/3");
        assert_eq!(events[0]["caption"], "Описание");
        assert_eq!(events[0]["token"], 1);
        assert_eq!(events[0]["session"], session);
        assert!(e.network_paused);
    }
}
