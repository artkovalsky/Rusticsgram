use super::*;

// A missing inbox boundary requires walking backward. Never guess a boundary
// after this many requests, even if TDLib returns very short pages.
const MAX_SEEK_PAGES: i64 = 128;

impl Engine {
    pub(super) fn unread_scope(&self, command: &V) -> bool {
        self.foreground
            && self.auth == "Ready"
            && self.chat != 0
            && !self.checking_forum
            && (self.forum.is_none() || self.topic_id() != 0)
            && command["chat"].as_i64() == Some(self.chat)
            && command["generation"].as_u64() == Some(self.generation)
            && command["topic"].as_i64() == Some(self.topic_id())
    }

    pub(super) fn unread_snapshot(&self) -> (i64, Option<i64>, i64) {
        if let Some(topic) = self.topic_snapshot() {
            (
                n(&topic["read"]),
                topic["unread"].as_i64(),
                n(&topic["last"]),
            )
        } else if let Some(chat) = self.chats.get(&self.chat) {
            (
                n(&chat["readInbox"]),
                chat["unread"].as_i64(),
                n(&chat["last"]),
            )
        } else {
            (0, Some(0), 0)
        }
    }

    pub(super) fn seek_unread(&mut self) -> bool {
        if self.chat == 0 || self.checking_forum || (self.forum.is_some() && self.topic_id() == 0) {
            return false;
        }
        if !self.foreground {
            // getSupergroup can finish after the activity stopped. Keep the
            // initial request paused until we can read a fresh inbox boundary.
            self.history.seeking_unread = true;
            self.history.suppress_seen = true;
            self.history.loading = false;
            self.dirty_history = true;
            return true;
        }
        let (read, count, _) = self.unread_snapshot();
        if count == Some(0) || count.is_some_and(|count| count < 0) {
            self.history.suppress_seen = false;
            return false;
        }
        self.clear_chat_search();
        self.history.seeking_unread = true;
        self.history.suppress_seen = true;
        self.history.loading = true;
        self.history.deleted.clear();
        if count.is_none() && self.topic_id() != 0 {
            self.history.page += 1;
            self.send(json!({"@type":"getForumTopic","chat_id":self.chat,"forum_topic_id":self.topic_id(),
                "@extra":["unreadTopic",self.generation,self.history.page,self.chat,self.topic_id()]}));
        } else {
            self.seek_page(
                read,
                if read == 0 { "backward" } else { "forward" },
                if read == 0 { 0 } else { read },
                0,
                0,
            );
        }
        self.dirty_history = true;
        true
    }

    pub(super) fn pause_unread(&mut self) {
        if self.history.seeking_unread && self.history.loading {
            self.history.page += 1;
            self.history.loading = false;
            self.dirty_history = true;
        }
    }

    pub(super) fn resume_unread(&mut self) {
        if self.history.seeking_unread && !self.history.loading {
            self.history.seeking_unread = false;
            if !self.seek_unread() && self.history.rows.is_empty() && self.chat != 0 {
                self.history_page(0);
            }
            self.dirty_history = true;
        }
    }

    fn seek_page(&mut self, read: i64, direction: &str, from: i64, candidate: i64, steps: i64) {
        if steps >= MAX_SEEK_PAGES {
            self.unread_failed();
            return;
        }
        if from == 0 {
            self.history.unread_scanned = 0;
            self.history.unread_stalls = 0;
        }
        self.history.page += 1;
        let (offset, limit) = if direction == "forward" {
            (-39, 40)
        } else {
            (0, 100)
        };
        self.request_history(
            from,
            offset,
            limit,
            json!([
                "unreadSeek",
                self.generation,
                self.history.page,
                self.chat,
                self.topic_id(),
                read,
                direction,
                from,
                candidate,
                steps
            ]),
        );
    }

    fn unread_failed(&mut self) {
        self.history.loading = false;
        self.history.seeking_unread = false;
        // Even when the previous page ended at the latest message, expose
        // the explicit return action while automatic read receipts are paused.
        self.history.detached = true;
        if !self.history.rows.is_empty() {
            let (_, _, last) = self.unread_snapshot();
            let newest = self.history.rows.last_key_value().map_or(0, |(&id, _)| id);
            if last == 0 || last > newest {
                self.history.newer = true;
            }
        }
        self.dirty_history = true;
        self.error("Не удалось найти первое непрочитанное сообщение");
    }

    fn unread_message(&self, message: &V) -> bool {
        n(&message["id"]) > 0
            && n(&message["chat_id"]) == self.chat
            && self.matches_topic(&message["topic_id"])
            && message["is_outgoing"] != true
            && message["scheduling_state"].is_null()
            && !self.history.deleted.contains(&n(&message["id"]))
    }

    fn install_unread(&mut self, page: &[V], target: i64, read: i64) -> bool {
        if target <= read
            || !page
                .iter()
                .any(|m| n(&m["id"]) == target && self.unread_message(m))
        {
            return false;
        }
        let (_, _, last) = self.unread_snapshot();
        self.history.rows.clear();
        self.history.seeking_unread = false;
        self.history.suppress_seen = false;
        self.history.loading = false;
        self.history.read = self.history.read.max(read);
        self.history.older = true;
        for message in page {
            self.put_message(message, true);
        }
        while self.history.rows.len() > WINDOW {
            let first = *self.history.rows.first_key_value().unwrap().0;
            let last = *self.history.rows.last_key_value().unwrap().0;
            if target.saturating_sub(first) <= last.saturating_sub(target) {
                self.history.rows.pop_last();
            } else {
                self.history.rows.pop_first();
            }
        }
        let newest = self.history.rows.last_key_value().map_or(0, |(&id, _)| id);
        self.history.newer = last == 0 || newest < last;
        self.history.detached = self.history.newer;
        self.history.unread_focus = target;
        self.dirty_history = true;
        true
    }

    fn unread_focus(&mut self, target: i64, read: i64, steps: i64) {
        if steps >= MAX_SEEK_PAGES {
            self.unread_failed();
            return;
        }
        self.history.page += 1;
        self.request_history(
            target,
            -20,
            40,
            json!([
                "unreadFocus",
                self.generation,
                self.history.page,
                self.chat,
                self.topic_id(),
                read,
                target,
                steps
            ]),
        );
    }

    pub(super) fn newer_page(&mut self) {
        if !self.history.newer || self.history.loading || self.history.seeking_unread {
            return;
        }
        let Some((&from, _)) = self.history.rows.last_key_value() else {
            return;
        };
        self.history.loading = true;
        self.history.page += 1;
        self.history.deleted.clear();
        self.request_history(
            from,
            -39,
            40,
            json!([
                "historyNewer",
                self.generation,
                self.history.page,
                self.chat,
                self.topic_id(),
                from
            ]),
        );
        self.dirty_history = true;
    }

    pub(super) fn unread_response(&mut self, value: &V) {
        let extra = &value["@extra"];
        if extra[1].as_u64() != Some(self.generation)
            || extra[2].as_u64() != Some(self.history.page)
            || extra[3].as_i64() != Some(self.chat)
            || extra[4].as_i64() != Some(self.topic_id())
            || !self.history.loading
        {
            return;
        }
        let tag = s(&extra[0]);
        if !self.foreground {
            self.history.loading = false;
            self.dirty_history = true;
            return;
        }
        if tag == "unreadRetry" {
            if ty(value) == "ok" {
                self.seek_page(
                    n(&extra[5]),
                    "backward",
                    n(&extra[6]),
                    n(&extra[7]),
                    n(&extra[8]),
                );
            } else {
                self.unread_failed();
            }
            return;
        }
        if tag == "unreadTopic" {
            if ty(value) != "forumTopic"
                || n(&value["info"]["forum_topic_id"]) != self.topic_id()
                || !self.apply_unread_topic(value)
            {
                self.unread_failed();
                return;
            }
            let (read, count, _) = self.unread_snapshot();
            if count == Some(0) {
                self.history.seeking_unread = false;
                self.history.suppress_seen = false;
                self.history.loading = false;
                self.history_page(0);
            } else {
                self.seek_page(
                    read,
                    if read == 0 { "backward" } else { "forward" },
                    if read == 0 { 0 } else { read },
                    0,
                    0,
                );
            }
            return;
        }
        if ty(value) == "error" && self.history.seeking_unread {
            let reason = s(&value["message"]).to_ascii_lowercase();
            let missing = n(&value["code"]) == 404
                || (n(&value["code"]) == 400
                    && (reason.contains("not found")
                        || reason.contains("invalid message")
                        || reason.contains("message_id_invalid")));
            if missing && (tag == "unreadFocus" || tag == "unreadSeek" && n(&extra[7]) != 0) {
                let read = n(&extra[5]);
                let steps = if tag == "unreadSeek" {
                    n(&extra[9]) + 1
                } else {
                    n(&extra[7]) + 1
                };
                self.seek_page(read, "backward", 0, 0, steps);
                return;
            }
        }
        if ty(value) != "messages" {
            if tag == "historyNewer" || tag == "newerCheck" {
                self.history.loading = false;
                self.dirty_history = true;
                self.error("Не удалось загрузить новые сообщения");
            } else {
                self.unread_failed();
            }
            return;
        }
        let page = array(&value["messages"]);
        if tag == "historyNewer" {
            let from = n(&extra[5]);
            if !page.iter().any(|m| {
                n(&m["id"]) == from
                    && n(&m["chat_id"]) == self.chat
                    && self.matches_topic(&m["topic_id"])
                    && !self.history.deleted.contains(&from)
            }) {
                self.history.loading = false;
                self.dirty_history = true;
                self.error("Не удалось подтвердить границу новых сообщений");
                return;
            }
            let progressed = page.iter().any(|m| {
                n(&m["id"]) > from
                    && n(&m["chat_id"]) == self.chat
                    && self.matches_topic(&m["topic_id"])
                    && !self.history.deleted.contains(&n(&m["id"]))
            });
            if !progressed {
                self.history.page += 1;
                self.request_history(
                    0,
                    0,
                    1,
                    json!([
                        "newerCheck",
                        self.generation,
                        self.history.page,
                        self.chat,
                        self.topic_id(),
                        from
                    ]),
                );
                return;
            }
            for m in page.iter().filter(|m| n(&m["id"]) > from) {
                self.put_message(m, true);
            }
            self.history.trim(false);
            self.history.suppress_seen = false;
            let (_, _, last) = self.unread_snapshot();
            let newest = self.history.rows.last_key_value().map_or(0, |(&id, _)| id);
            self.history.newer = last == 0 || newest < last;
            self.history.detached = self.history.newer;
            self.history.loading = false;
            self.dirty_history = true;
            return;
        }
        if tag == "newerCheck" {
            let from = n(&extra[5]);
            let newest = page
                .iter()
                .filter(|m| n(&m["chat_id"]) == self.chat && self.matches_topic(&m["topic_id"]))
                .map(|m| n(&m["id"]))
                .max()
                .unwrap_or(0);
            self.history.loading = false;
            if newest > 0 && newest <= from {
                self.history.suppress_seen = false;
                self.history.newer = false;
                self.history.detached = false;
            } else {
                self.error("Не удалось загрузить промежуточные сообщения");
            }
            self.dirty_history = true;
            return;
        }
        let read = n(&extra[5]);
        let (current_read, count, _) = self.unread_snapshot();
        if count == Some(0) {
            self.history.seeking_unread = false;
            self.history.suppress_seen = false;
            self.history.loading = false;
            if self.history.rows.is_empty() {
                self.history_page(0);
            }
            self.dirty_history = true;
            return;
        }
        if current_read != read {
            let steps = if tag == "unreadSeek" {
                n(&extra[9]) + 1
            } else {
                n(&extra[7]) + 1
            };
            self.seek_page(
                current_read,
                if current_read == 0 {
                    "backward"
                } else {
                    "forward"
                },
                if current_read == 0 { 0 } else { current_read },
                0,
                steps,
            );
            return;
        }
        if tag == "unreadFocus" {
            let target = n(&extra[6]);
            if !self.install_unread(page, target, read) {
                let steps = n(&extra[7]) + 1;
                self.seek_page(
                    read,
                    if read == 0 { "backward" } else { "forward" },
                    if read == 0 { 0 } else { read },
                    0,
                    steps,
                );
            }
            return;
        }
        let direction = s(&extra[6]);
        let from = n(&extra[7]);
        let mut candidate = n(&extra[8]);
        let steps = n(&extra[9]) + 1;
        let valid: Vec<&V> = page
            .iter()
            .filter(|m| {
                n(&m["chat_id"]) == self.chat
                    && self.matches_topic(&m["topic_id"])
                    && !self.history.deleted.contains(&n(&m["id"]))
            })
            .collect();
        if direction == "forward" {
            // An absent anchor may have been deleted. Walk back from the latest
            // message to establish the boundary before choosing a candidate.
            if !valid.iter().any(|m| n(&m["id"]) == from) {
                self.seek_page(read, "backward", 0, 0, steps);
                return;
            }
            let target = valid
                .iter()
                .filter(|m| n(&m["id"]) > read && self.unread_message(m))
                .map(|m| n(&m["id"]))
                .min();
            if let Some(target) = target {
                let owned: Vec<V> = valid.into_iter().cloned().collect();
                if !self.install_unread(&owned, target, read) {
                    self.unread_failed();
                }
                return;
            }
            let newest = valid.iter().map(|m| n(&m["id"])).max().unwrap_or(from);
            if newest <= from {
                self.seek_page(read, "backward", 0, 0, steps);
            } else {
                self.seek_page(read, "forward", newest, 0, steps);
            }
        } else {
            for m in &valid {
                let id = n(&m["id"]);
                if id > read && (from == 0 || id < from) && self.unread_message(m) {
                    self.history.unread_scanned += 1;
                    if candidate == 0 || id < candidate {
                        candidate = id;
                    }
                }
            }
            let oldest = valid.iter().map(|m| n(&m["id"])).min();
            let stalled = from != 0 && oldest == Some(from);
            // TDLib can return just the anchor while it preloads an older segment.
            // Don't treat a gap as the beginning of history. Count the overlapping
            // anchor only once and retry if the inbox still reports unseen rows.
            let reached_boundary = oldest.is_some_and(|id| id > 0 && id <= read)
                || (stalled && count == Some(self.history.unread_scanned));
            if reached_boundary {
                if candidate != 0 {
                    if valid.iter().any(|m| n(&m["id"]) == candidate) {
                        let owned: Vec<V> = valid.into_iter().cloned().collect();
                        if !self.install_unread(&owned, candidate, read) {
                            self.unread_failed();
                        }
                    } else {
                        self.unread_focus(candidate, read, steps);
                    }
                } else {
                    self.unread_failed();
                }
            } else if stalled {
                if self.history.unread_stalls >= 3 || steps >= MAX_SEEK_PAGES {
                    self.unread_failed();
                    return;
                }
                self.history.unread_stalls += 1;
                self.history.page += 1;
                let seconds = 0.4 * f64::from(self.history.unread_stalls);
                self.send(json!({"@type":"setAlarm","seconds":seconds,
                    "@extra":["unreadRetry",self.generation,self.history.page,self.chat,self.topic_id(),read,from,candidate,steps]}));
            } else if let Some(oldest) = oldest.filter(|&id| id > 0 && (from == 0 || id < from)) {
                self.history.unread_stalls = 0;
                self.seek_page(read, "backward", oldest, candidate, steps);
            } else {
                // Empty initial pages cannot establish a first unread message.
                self.unread_failed();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn message(id: i64, outgoing: bool) -> V {
        json!({"@type":"message","id":id,"chat_id":77,"is_outgoing":outgoing,
            "content":{"@type":"messageText","text":{"text":id.to_string()}}})
    }

    fn engine() -> Engine {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            ..Default::default()
        };
        engine.remember_chat(&json!({"@type":"chat","id":77,"title":"Chat",
            "type":{"@type":"chatTypePrivate","user_id":8},"unread_count":3,
            "last_read_inbox_message_id":100,"last_message":{"id":140}}));
        engine
    }

    #[test]
    fn open_unread_focuses_first_incoming_after_read_inbox() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let request = engine.requests.last().unwrap().clone();
        assert_eq!(ty(&request), "getChatHistory");
        assert_eq!(request["from_message_id"], 100);
        assert!(n(&request["offset"]) < 0);
        engine.update(&json!({"@type":"messages","@extra":request["@extra"],
            "messages":[message(140,false),message(130,true),message(120,false),message(100,false)]}));
        let history = engine
            .flush()
            .into_iter()
            .find(|e| e["event"] == "history")
            .unwrap();
        assert_eq!(history["focus"], 120);
        assert_eq!(history["unreadFocus"], true);
        assert_eq!(history["chat"]["readInbox"], 100);
        assert_eq!(history["chat"]["unread"], 3);
    }

    #[test]
    fn unread_button_refreshes_when_another_device_reads_the_chat() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        reply(
            &mut engine,
            json!([message(140, false), message(100, false)]),
        );
        assert_eq!(history(&mut engine)["chat"]["unread"], 3);
        engine.update(&json!({"@type":"updateChatReadInbox","chat_id":77,
            "last_read_inbox_message_id":140,"unread_count":0}));
        let event = history(&mut engine);
        assert_eq!(event["chat"]["unread"], 0);
        assert_eq!(event["chat"]["readInbox"], 140);
        assert_eq!(event["unreadFocus"], false);
    }

    #[test]
    fn unread_failure_always_leaves_a_visible_way_back_to_live_history() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77}));
        reply(
            &mut engine,
            json!([message(140, false), message(130, false)]),
        );
        let generation = engine.generation;
        engine.command(&json!({"cmd":"unread","chat":77,"topic":0,"generation":generation}));
        let extra = engine.requests.last().unwrap()["@extra"].clone();
        engine.update(&json!({"@type":"error","code":500,"message":"offline","@extra":extra}));
        assert!(engine.history.suppress_seen);
        assert_eq!(history(&mut engine)["detached"], true);
        engine.command(&json!({"cmd":"latest"}));
        assert!(!engine.history.suppress_seen);
        assert_eq!(engine.requests.last().unwrap()["from_message_id"], 0);
    }

    #[test]
    fn unread_focus_survives_the_history_window_limit() {
        let mut engine = engine();
        engine.chats.get_mut(&77).unwrap()["readInbox"] = json!(10);
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let request = engine.requests.last().unwrap().clone();
        // The inbox anchor was removed while the request was in flight.
        engine.update(&json!({"@type":"messages","@extra":request["@extra"],"messages":[]}));
        let request = engine.requests.last().unwrap().clone();
        let page: Vec<V> = (10..110).rev().map(|id| message(id, id != 11)).collect();
        engine.update(&json!({"@type":"messages","@extra":request["@extra"],"messages":page}));
        let history = engine
            .flush()
            .into_iter()
            .find(|e| e["event"] == "history")
            .unwrap();
        assert_eq!(history["focus"], 11);
        assert!(array(&history["items"]).iter().any(|m| m["id"] == 11));
        assert!(array(&history["items"]).len() <= WINDOW);
        assert_eq!(history["newer"], true);
    }

    fn reply(engine: &mut Engine, messages: V) {
        let request = engine.requests.last().unwrap().clone();
        engine.update(&json!({"@type":"messages","@extra":request["@extra"],"messages":messages}));
    }

    fn history(engine: &mut Engine) -> V {
        engine
            .flush()
            .into_iter()
            .find(|e| e["event"] == "history")
            .unwrap()
    }

    #[test]
    fn zero_boundary_walks_back_and_keeps_seen_blocked_until_focus() {
        let mut engine = engine();
        engine.chats.get_mut(&77).unwrap()["readInbox"] = json!(0);
        engine.chats.get_mut(&77).unwrap()["unread"] = json!(2);
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        assert_eq!(engine.requests.last().unwrap()["from_message_id"], 0);
        reply(
            &mut engine,
            json!([message(140, true), message(130, false), message(120, true)]),
        );
        assert_eq!(engine.requests.last().unwrap()["from_message_id"], 120);
        let request_count = engine.requests.len();
        engine.command(
            &json!({"cmd":"seen","chat":77,"generation":engine.generation,"topic":0,"ids":[130]}),
        );
        assert_eq!(engine.requests.len(), request_count);
        reply(
            &mut engine,
            json!([message(120, true), message(110, false), message(100, true)]),
        );
        reply(&mut engine, json!([message(100, true), message(90, true)]));
        reply(&mut engine, json!([message(90, true)]));
        let focus = engine.requests.last().unwrap();
        assert_eq!(focus["@extra"][0], "unreadFocus");
        assert_eq!(focus["from_message_id"], 110);
        reply(
            &mut engine,
            json!([message(120, true), message(110, false), message(100, true)]),
        );
        let event = history(&mut engine);
        assert_eq!(event["focus"], 110);
        assert_eq!(event["newer"], true);
        assert!(!engine.requests.iter().any(|r| ty(r) == "viewMessages"));
    }

    #[test]
    fn a_single_repeated_anchor_is_not_proof_of_the_first_unread() {
        let mut engine = engine();
        engine.chats.get_mut(&77).unwrap()["readInbox"] = json!(0);
        engine.chats.get_mut(&77).unwrap()["unread"] = json!(2);
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        reply(
            &mut engine,
            json!([message(140, false), message(130, true)]),
        );
        reply(&mut engine, json!([message(130, true)]));
        assert!(engine.history.seeking_unread && engine.history.suppress_seen);
        let wait = engine.requests.last().unwrap().clone();
        assert_eq!(ty(&wait), "setAlarm");
        engine.update(&json!({"@type":"ok","@extra":wait["@extra"]}));
        assert_eq!(engine.requests.last().unwrap()["from_message_id"], 130);
        reply(
            &mut engine,
            json!([message(130, true), message(120, false)]),
        );
        reply(&mut engine, json!([message(120, false)]));
        assert_eq!(history(&mut engine)["focus"], 120);
        assert!(!engine.history.suppress_seen);
    }

    #[test]
    fn incomplete_history_retries_are_bounded_and_do_not_trigger_receipts() {
        let mut engine = engine();
        engine.chats.get_mut(&77).unwrap()["readInbox"] = json!(0);
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        reply(&mut engine, json!([message(140, false)]));
        for _ in 0..8 {
            if !engine.history.loading {
                break;
            }
            let req = engine.requests.last().unwrap().clone();
            if ty(&req) == "setAlarm" {
                engine.update(&json!({"@type":"ok","@extra":req["@extra"]}));
            } else {
                reply(&mut engine, json!([message(140, false)]));
            }
        }
        let event = history(&mut engine);
        assert_eq!(event["focus"], 0);
        assert_eq!(event["detached"], true);
        assert_eq!(event["loading"], false);
        assert!(engine.history.suppress_seen);
    }

    #[test]
    fn deleted_anchor_does_not_skip_an_earlier_incoming_message() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        reply(
            &mut engine,
            json!([message(140, true), message(130, false), message(120, false)]),
        );
        assert_eq!(engine.requests.last().unwrap()["from_message_id"], 0);
        reply(
            &mut engine,
            json!([message(140, true), message(130, false), message(120, false)]),
        );
        reply(
            &mut engine,
            json!([message(120, false), message(110, false), message(90, true)]),
        );
        assert_eq!(history(&mut engine)["focus"], 110);
    }

    #[test]
    fn missing_history_and_seek_limit_never_fabricate_a_focus() {
        let mut engine = engine();
        engine.chats.get_mut(&77).unwrap()["readInbox"] = json!(0);
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        for i in 0..MAX_SEEK_PAGES {
            let id = 1000 - i;
            reply(
                &mut engine,
                if i == 0 {
                    json!([message(id, true)])
                } else {
                    json!([message(id + 1, true), message(id, true)])
                },
            );
        }
        assert!(!engine.history.loading && !engine.history.seeking_unread);
        assert!(engine.history.rows.is_empty());
        assert!(engine.flush().iter().any(|e| e["event"] == "error"));
        assert!(!engine.requests.iter().any(|r| ty(r) == "viewMessages"));
    }

    #[test]
    fn newer_pages_require_the_current_scope_and_never_jump_to_latest() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        reply(
            &mut engine,
            json!([message(120, false), message(100, false)]),
        );
        let event = history(&mut engine);
        assert_eq!(event["newer"], true);
        let generation = engine.generation;
        let count = engine.requests.len();
        for command in [
            json!({"cmd":"newer","chat":77,"generation":generation,"topic":1}),
            json!({"cmd":"newer","chat":77,"generation":generation+1,"topic":0}),
            json!({"cmd":"newer","chat":77,"generation":generation}),
        ] {
            engine.command(&command);
        }
        assert_eq!(engine.requests.len(), count);
        engine.command(&json!({"cmd":"newer","chat":77,"generation":generation,"topic":0}));
        let request = engine.requests.last().unwrap();
        assert_eq!(request["from_message_id"], 120);
        assert_eq!(request["offset"], -39);
        reply(
            &mut engine,
            json!([message(130, true), message(120, false)]),
        );
        let event = history(&mut engine);
        assert_eq!(event["newer"], true);
        assert!(array(&event["items"]).iter().any(|m| m["id"] == 130));
        engine.command(&json!({"cmd":"newer","chat":77,"generation":generation,"topic":0}));
        reply(
            &mut engine,
            json!([message(140, false), message(130, true)]),
        );
        let event = history(&mut engine);
        assert_eq!(event["newer"], false);
        assert_eq!(event["detached"], false);
        engine.command(&json!({"cmd":"latest"}));
        assert_eq!(engine.requests.last().unwrap()["from_message_id"], 0);
    }

    #[test]
    fn secret_chats_use_chat_history_and_legacy_open_still_starts_at_latest() {
        let mut engine = engine();
        engine.chats.get_mut(&77).unwrap()["secret"] = json!(42);
        engine.command(&json!({"cmd":"open","id":77}));
        assert_eq!(engine.requests.last().unwrap()["from_message_id"], 0);
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let req = engine.requests.last().unwrap();
        assert_eq!(ty(req), "getChatHistory");
        assert_eq!(req["from_message_id"], 100);
        reply(
            &mut engine,
            json!([message(120, false), message(100, false)]),
        );
        assert_eq!(history(&mut engine)["focus"], 120);
    }

    fn forum_with_unread_topic() -> Engine {
        let mut engine = engine();
        engine.remember_chat(&json!({"@type":"chat","id":77,"title":"Forum",
            "type":{"@type":"chatTypeSupergroup","supergroup_id":42,"is_channel":false},
            "unread_count":20,"last_read_inbox_message_id":100,"last_message":{"id":1000}}));
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let check = engine.requests.last().unwrap().clone();
        engine.update(
            &json!({"@type":"supergroup","id":42,"is_forum":true,"@extra":check["@extra"]}),
        );
        let listing = engine.requests.last().unwrap().clone();
        engine.update(&json!({"@type":"forumTopics","@extra":listing["@extra"],
            "topics":[{"info":{"@type":"forumTopicInfo","chat_id":77,"forum_topic_id":2,"name":"Topic"},
                "unread_count":3,"last_read_inbox_message_id":900,"last_message":{"id":990},"order":100}],
            "next_offset_date":0,"next_offset_message_id":0,"next_offset_forum_topic_id":0}));
        let generation = engine.generation;
        engine.command(
            &json!({"cmd":"forumOpen","id":2,"chat":77,"generation":generation,"openUnread":true}),
        );
        engine
    }

    #[test]
    fn partial_topic_reads_in_the_background_refresh_the_counter_after_resume() {
        let mut engine = forum_with_unread_topic();
        let mut incoming = message(910, false);
        let mut anchor = message(900, false);
        for item in [&mut incoming, &mut anchor] {
            item["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":2});
        }
        reply(&mut engine, json!([incoming, anchor]));
        assert_eq!(history(&mut engine)["chat"]["unread"], 3);
        engine.requests.clear();
        engine.command(&json!({"cmd":"foreground","active":false}));
        engine.update(
            &json!({"@type":"updateForumTopic","chat_id":77,"forum_topic_id":2,
            "last_read_inbox_message_id":920,"last_read_outbox_message_id":0,"is_pinned":false}),
        );
        assert!(!engine.requests.iter().any(|r| ty(r) == "getForumTopic"));
        engine.command(&json!({"cmd":"foreground","active":true}));
        let count = engine
            .requests
            .iter()
            .find(|r| ty(r) == "getForumTopic")
            .expect("refresh the topic")
            .clone();
        assert_eq!(count["forum_topic_id"], 2);
        engine.update(&json!({"@type":"forumTopic","@extra":count["@extra"],
            "info":{"@type":"forumTopicInfo","chat_id":77,"forum_topic_id":2},
            "last_read_inbox_message_id":920,"unread_count":1,"last_message":{"id":990}}));
        let event = history(&mut engine);
        assert_eq!(event["chat"]["unread"], 1);
        assert_eq!(event["chat"]["readInbox"], 920);
        assert_eq!(event["focus"], 0);
    }

    #[test]
    fn forum_topics_use_their_own_inbox_and_refresh_changed_counts() {
        let mut engine = forum_with_unread_topic();
        let req = engine.requests.last().unwrap();
        assert_eq!(ty(req), "getForumTopicHistory");
        assert_eq!(req["forum_topic_id"], 2);
        assert_eq!(req["from_message_id"], 900);
        let topic = json!({"@type":"messageTopicForum","forum_topic_id":2});
        let mut incoming = message(910, false);
        incoming["topic_id"] = topic.clone();
        let mut anchor = message(900, false);
        anchor["topic_id"] = topic;
        reply(&mut engine, json!([incoming, anchor]));
        let event = history(&mut engine);
        assert_eq!(event["focus"], 910);
        assert_eq!(event["chat"]["readInbox"], 900);
        assert_eq!(event["chat"]["unread"], 3);
        engine.update(
            &json!({"@type":"updateForumTopic","chat_id":77,"forum_topic_id":2,
            "last_read_inbox_message_id":920,"last_read_outbox_message_id":0,"is_pinned":false}),
        );
        let req = engine.requests.last().unwrap().clone();
        assert_eq!(ty(&req), "getForumTopic");
        engine.update(&json!({"@type":"forumTopic","@extra":req["@extra"],
            "info":{"@type":"forumTopicInfo","chat_id":77,"forum_topic_id":2},
            "last_read_inbox_message_id":920,"unread_count":1,"last_message":{"id":990}}));
        let event = history(&mut engine);
        assert_eq!(event["chat"]["readInbox"], 920);
        assert_eq!(event["chat"]["unread"], 1);
        let mut next = message(995, false);
        next["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":2});
        engine.update(&json!({"@type":"updateNewMessage","message":next}));
        let event = history(&mut engine);
        assert_eq!(event["chat"]["unread"], 2);
        assert!(array(&event["items"]).iter().all(|m| m["id"] != 995));
        engine.command(&json!({"cmd":"latest"}));
        let latest = engine.requests.last().unwrap();
        assert_eq!(ty(latest), "getForumTopicHistory");
        assert_eq!(latest["from_message_id"], 0);
    }

    #[test]
    fn closing_a_search_without_results_does_not_leave_the_chat_empty() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let seek = engine.requests.last().unwrap().clone();
        let generation = engine.generation;
        engine.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":generation,"token":1,"query":"text"}),
        );
        let search = engine.requests.last().unwrap().clone();
        engine
            .update(&json!({"@type":"foundChatMessages","@extra":search["@extra"],"messages":[]}));
        engine.update(&json!({"@type":"messages","@extra":seek["@extra"],
            "messages":[message(120,false),message(100,false)]}));
        engine
            .command(&json!({"cmd":"chatSearchClose","chat":77,"generation":generation,"token":1}));
        let event = history(&mut engine);
        assert_eq!(event["focus"], 120);
        assert_eq!(event["unreadFocus"], true);
        assert!(!engine.history.suppress_seen);
    }

    #[test]
    fn stale_seen_and_cancelled_seek_cannot_change_read_state() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let seek = engine.requests.last().unwrap().clone();
        engine.command(&json!({"cmd":"chatSearch","chat":77,"generation":engine.generation,"token":1,"query":"text"}));
        let search = engine.requests.last().unwrap().clone();
        engine.update(
            &json!({"@type":"foundChatMessages","@extra":search["@extra"],
            "messages":[message(101,false)]}),
        );
        assert_eq!(engine.requests.last().unwrap()["from_message_id"], 101);
        engine.update(&json!({"@type":"messages","@extra":seek["@extra"],
            "messages":[message(120,false),message(100,false)]}));
        assert!(engine.history.rows.is_empty());
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        reply(
            &mut engine,
            json!([message(120, false), message(100, false)]),
        );
        let event = history(&mut engine);
        let generation = event["generation"].clone();
        let page = event["page"].as_u64().unwrap();
        let count = engine.requests.len();
        engine.command(&json!({"cmd":"seen","chat":77,"generation":generation,"topic":0,"page":page-1,"ids":[120]}));
        assert_eq!(engine.requests.len(), count);
        engine.command(&json!({"cmd":"seen","chat":77,"generation":generation,"topic":0,"page":page,"ids":[120]}));
        assert_eq!(ty(engine.requests.last().unwrap()), "viewMessages");
    }

    #[test]
    fn newer_errors_and_empty_pages_preserve_the_gap() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        reply(
            &mut engine,
            json!([message(120, false), message(100, false)]),
        );
        let event = history(&mut engine);
        let generation = event["generation"].clone();
        engine.command(&json!({"cmd":"newer","chat":77,"generation":generation,"topic":0}));
        let req = engine.requests.last().unwrap().clone();
        engine.update(
            &json!({"@type":"error","code":500,"message":"offline","@extra":req["@extra"]}),
        );
        assert!(engine.history.newer && !engine.history.loading);
        engine.command(&json!({"cmd":"newer","chat":77,"generation":generation,"topic":0}));
        reply(&mut engine, json!([message(130, false)]));
        assert!(engine.history.newer && !engine.history.loading);
        assert!(!engine.history.rows.contains_key(&130));
        engine.command(&json!({"cmd":"newer","chat":77,"generation":generation,"topic":0}));
        reply(&mut engine, json!([message(120, false)]));
        assert_eq!(engine.requests.last().unwrap()["@extra"][0], "newerCheck");
        reply(&mut engine, json!([]));
        assert!(engine.history.newer && !engine.history.loading);
        assert!(!engine.history.rows.contains_key(&140));
    }

    #[test]
    fn a_group_identified_in_the_background_still_opens_at_the_unread_boundary() {
        let mut engine = engine();
        engine.remember_chat(&json!({"@type":"chat","id":77,"title":"Group",
            "type":{"@type":"chatTypeSupergroup","supergroup_id":42,"is_channel":false},
            "unread_count":3,"last_read_inbox_message_id":100,"last_message":{"id":140}}));
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let check = engine.requests.last().unwrap().clone();
        assert_eq!(ty(&check), "getSupergroup");
        engine.command(&json!({"cmd":"foreground","active":false}));
        engine.update(
            &json!({"@type":"supergroup","id":42,"is_forum":false,"@extra":check["@extra"]}),
        );
        assert!(!engine.requests.iter().any(|r| ty(r) == "getChatHistory"));
        engine.update(&json!({"@type":"updateNewMessage","message":message(150,false)}));
        assert!(engine.history.rows.is_empty());
        engine.update(
            &json!({"@type":"updateChatReadInbox","chat_id":77,"unread_count":2,
            "last_read_inbox_message_id":120}),
        );
        engine.command(&json!({"cmd":"foreground","active":true}));
        let request = engine
            .requests
            .iter()
            .find(|r| ty(r) == "getChatHistory")
            .unwrap()
            .clone();
        assert_eq!(request["from_message_id"], 120);
        assert_eq!(request["@extra"][0], "unreadSeek");
        engine.update(&json!({"@type":"messages","@extra":request["@extra"],
            "messages":[message(150,false),message(140,false),message(120,false)]}));
        assert_eq!(history(&mut engine)["focus"], 140);
        assert!(!engine.requests.iter().any(|r| ty(r) == "viewMessages"));
    }

    #[test]
    fn another_device_reading_everything_during_pause_restores_a_live_timeline() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        engine.command(&json!({"cmd":"foreground","active":false}));
        engine.update(&json!({"@type":"updateNewMessage","message":message(150,false)}));
        engine.update(
            &json!({"@type":"updateChatReadInbox","chat_id":77,"unread_count":0,
            "last_read_inbox_message_id":150}),
        );
        engine.command(&json!({"cmd":"foreground","active":true}));
        let request = engine
            .requests
            .iter()
            .rev()
            .find(|r| ty(r) == "getChatHistory")
            .unwrap()
            .clone();
        assert_eq!(request["from_message_id"], 0);
        engine.update(
            &json!({"@type":"messages","@extra":request["@extra"],"messages":[message(150,false)]}),
        );
        engine.update(&json!({"@type":"updateNewMessage","message":message(160,false)}));
        let event = history(&mut engine);
        assert_eq!(event["detached"], false);
        assert_eq!(event["newer"], false);
        assert!(engine.history.rows.contains_key(&160));
    }

    #[test]
    fn unread_seek_resumes_after_background_and_rejects_the_old_response() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let old = engine.requests.last().unwrap().clone();
        engine.command(&json!({"cmd":"foreground","active":false}));
        engine.update(&json!({"@type":"messages","@extra":old["@extra"],
            "messages":[message(120,false),message(100,false)]}));
        engine.command(&json!({"cmd":"foreground","active":true}));
        let resumed = engine
            .requests
            .iter()
            .rev()
            .find(|r| r["@extra"][0] == "unreadSeek")
            .unwrap()
            .clone();
        assert_ne!(resumed["@extra"], old["@extra"]);
        engine.update(&json!({"@type":"messages","@extra":old["@extra"],
            "messages":[message(120,false),message(100,false)]}));
        assert!(engine.history.rows.is_empty());
        engine.update(&json!({"@type":"messages","@extra":resumed["@extra"],
            "messages":[message(120,false),message(100,false)]}));
        assert_eq!(history(&mut engine)["focus"], 120);
    }

    #[test]
    fn live_messages_do_not_fill_a_gap_while_seeking_unread() {
        let mut engine = engine();
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let seek = engine.requests.last().unwrap().clone();
        engine.update(&json!({"@type":"updateNewMessage","message":message(200,false)}));
        assert!(engine.history.rows.is_empty());
        engine.update(&json!({"@type":"messages","@extra":seek["@extra"],
            "messages":[message(140,false),message(120,false),message(100,false)]}));
        let event = history(&mut engine);
        assert_eq!(event["focus"], 120);
        assert_eq!(event["newer"], true);
        assert!(!engine.requests.iter().any(|r| ty(r) == "viewMessages"));
    }
}
