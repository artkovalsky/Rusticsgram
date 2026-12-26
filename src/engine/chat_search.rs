use super::*;

#[derive(Default)]
pub(super) struct ChatSearch {
    serial: u64,
    query: String,
    token: i64,
    ids: Vec<i64>,
    index: usize,
    next: i64,
    secret_offset: String,
    loading: bool,
    pub(super) focus: i64,
    pub(super) pending_jump: bool,
}

impl Engine {
    pub(super) fn clear_chat_search(&mut self) {
        self.chat_search.serial += 1;
        self.chat_search.query.clear();
        self.chat_search.ids.clear();
        self.chat_search.secret_offset.clear();
        self.chat_search.next = 0;
        self.chat_search.loading = false;
        self.chat_search.focus = 0;
        if self.chat_search.pending_jump {
            self.history.page += 1;
            self.history.loading = false;
            self.dirty_history = true;
            self.chat_search.pending_jump = false;
        }
    }
    pub(super) fn chat_search_command(&mut self, c: &V) {
        if self.auth != "Ready"
            || !self.foreground
            || self.chat == 0
            || self.chat != n(&c["chat"])
            || self.generation != c["generation"].as_u64().unwrap_or_default()
        {
            return;
        }
        match s(&c["cmd"]) {
            "chatSearchClose" if n(&c["token"]) == self.chat_search.token => {
                self.clear_chat_search()
            }
            "chatSearch" => {
                self.clear_chat_search();
                self.chat_search.token = n(&c["token"]);
                self.chat_search.query = clip(s(&c["query"]).trim(), 256);
                self.chat_search.ids.clear();
                self.chat_search.index = 0;
                self.chat_search.next = 0;
                self.chat_search.loading = false;
                if self.chat_search.query.is_empty() {
                    self.chat_search_event("");
                    return;
                }
                self.chat_search_page(0);
            }
            "chatSearchStep"
                if n(&c["token"]) == self.chat_search.token
                    && !self.chat_search.loading
                    && !self.chat_search.query.is_empty() =>
            {
                if self.chat_search.ids.is_empty() {
                    if self.chat_search.next != 0 {
                        self.chat_search_page(self.chat_search.next);
                    }
                    return;
                }
                if n(&c["direction"]) < 0 {
                    if self.chat_search.index > 0 {
                        self.chat_search.index -= 1;
                    }
                } else if self.chat_search.index + 1 < self.chat_search.ids.len() {
                    self.chat_search.index += 1;
                } else if self.chat_search.next != 0 && self.chat_search.ids.len() < 500 {
                    self.chat_search_page(self.chat_search.next);
                    return;
                }
                let id = self.chat_search.ids[self.chat_search.index];
                self.jump_to_message(id);
                self.chat_search_event("");
            }
            _ => {}
        }
    }
    fn chat_search_page(&mut self, from: i64) {
        self.chat_search.loading = true;
        let secret = n(&self.chats[&self.chat]["secret"]) != 0;
        if secret {
            self.send(json!({"@type":"searchSecretMessages", "chat_id":self.chat,
                "query":self.chat_search.query, "offset":self.chat_search.secret_offset,
                "limit":50, "filter":null,
                "@extra":["chatSearch",self.generation,self.chat_search.serial,self.chat_search.secret_offset,true]}));
        } else {
            self.send(json!({"@type":"searchChatMessages", "chat_id":self.chat,
                "topic_id":self.topic_key(), "query":self.chat_search.query, "sender_id":null,
                "from_message_id":from, "offset":0, "limit":50, "filter":null,
                "@extra":["chatSearch",self.generation,self.chat_search.serial,from,false]}));
        }
        self.chat_search_event("");
    }
    fn chat_search_event(&mut self, error: &str) {
        self.events.push(json!({"event":"chatSearch", "chat":self.chat,"generation":self.generation,
            "token":self.chat_search.token, "index":if self.chat_search.ids.is_empty(){0}else{self.chat_search.index+1},
            "count":self.chat_search.ids.len(), "more":self.chat_search.next!=0, "limited":self.chat_search.ids.len()>=500,
            "loading":self.chat_search.loading, "error":error}));
    }
    pub(super) fn chat_search_response(&mut self, u: &V) {
        let e = &u["@extra"];
        if self.auth != "Ready"
            || !self.foreground
            || n(&e[1]) != self.generation as i64
            || n(&e[2]) != self.chat_search.serial as i64
            || !self.chat_search.loading
        {
            return;
        }
        self.chat_search.loading = false;
        let secret = e[4] == true;
        if ty(u)
            != if secret {
                "foundMessages"
            } else {
                "foundChatMessages"
            }
        {
            self.chat_search_event("Не удалось выполнить поиск");
            return;
        }
        let before = self.chat_search.ids.len();
        for m in array(&u["messages"]) {
            let id = n(&m["id"]);
            if id > 0
                && n(&m["chat_id"]) == self.chat
                && self.matches_topic(&m["topic_id"])
                && !self.chat_search.ids.contains(&id)
                && self.chat_search.ids.len() < 500
            {
                self.chat_search.ids.push(id);
            }
        }
        if secret {
            let next = s(&u["next_offset"]);
            self.chat_search.secret_offset =
                if next == s(&e[3]) || self.chat_search.ids.len() >= 500 {
                    String::new()
                } else {
                    next.to_owned()
                };
            self.chat_search.next = if self.chat_search.secret_offset.is_empty() {
                0
            } else {
                1
            };
        } else {
            let next = n(&u["next_from_message_id"]);
            self.chat_search.next = if next == n(&e[3]) || self.chat_search.ids.len() >= 500 {
                0
            } else {
                next
            };
        }
        if self.chat_search.ids.len() > before {
            self.chat_search.index = before;
            let id = self.chat_search.ids[before];
            self.jump_to_message(id);
        }
        self.chat_search_event("");
    }
    pub(super) fn jump_to_message(&mut self, id: i64) {
        if self.chat == 0 || id <= 0 {
            return;
        }
        self.history.seeking_unread = false;
        self.history.unread_focus = 0;
        self.history.suppress_seen = false;
        if self.history.rows.contains_key(&id) {
            self.history.page += 1;
            self.history.loading = false;
            self.chat_search.pending_jump = false;
            self.chat_search.focus = id;
            self.dirty_history = true;
            return;
        }
        self.history.page += 1;
        self.history.loading = true;
        self.chat_search.pending_jump = true;
        self.history.deleted.clear();
        self.request_history(
            id,
            -20,
            40,
            json!(["history", self.generation, self.history.page, id, true]),
        );
        self.dirty_history = true;
    }
}
#[cfg(test)]
mod tests {
    use super::*;

    fn engine() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Default::default()
        };
        e.chats.insert(77, json!({"id":77,"secret":0}));
        e
    }
    fn command(e: &mut Engine, cmd: &str, token: i64, query: &str) {
        e.command(
            &json!({"cmd":cmd,"chat":77,"generation":3,"token":token,"query":query,"direction":1}),
        );
    }
    fn result(e: &mut Engine, req: &V, messages: V, next: i64) {
        e.update(&json!({"@type":"foundChatMessages","@extra":req["@extra"],"messages":messages,"next_from_message_id":next}));
    }
    #[test]
    fn paginates_and_cancels_stale_search_and_jump() {
        let mut e = engine();
        command(&mut e, "chatSearch", 1, "first");
        let old = e.requests.last().unwrap().clone();
        assert_eq!(ty(&old), "searchChatMessages");
        assert_eq!(old["topic_id"], V::Null);
        command(&mut e, "chatSearch", 2, "second");
        result(&mut e, &old, json!([{"id":90,"chat_id":77}]), 0);
        assert!(e.chat_search.ids.is_empty());
        let req = e.requests.last().unwrap().clone();
        result(&mut e, &req, json!([{"id":80,"chat_id":77}]), 70);
        let jump = e.requests.last().unwrap().clone();
        assert_eq!(ty(&jump), "getChatHistory");
        assert_eq!(jump["offset"], -20);
        command(&mut e, "chatSearch", 3, "third");
        e.update(&json!({"@type":"messages","@extra":jump["@extra"],"messages":[{"id":80,"chat_id":77}]}));
        assert!(!e.history.rows.contains_key(&80));
        let req = e.requests.last().unwrap().clone();
        result(&mut e, &req, json!([]), 70);
        command(&mut e, "chatSearchStep", 3, "");
        let next = e.requests.last().unwrap().clone();
        assert_eq!(next["from_message_id"], 70);
        result(&mut e, &next, json!([{"id":60,"chat_id":77}]), 0);
        assert_eq!(e.chat_search.ids, vec![60]);
    }
    #[test]
    fn missing_search_hit_restores_initial_history_once() {
        for reply in [
            json!({"@type":"messages","messages":[]}),
            json!({"@type":"error","code":404}),
        ] {
            let mut e = engine();
            e.history_page(0);
            e.jump_to_message(42);
            let mut response = reply;
            response["@extra"] = e.requests.last().unwrap()["@extra"].clone();
            e.update(&response);
            let req = e.requests.last().unwrap();
            assert_eq!(ty(req), "getChatHistory");
            assert_eq!(req["from_message_id"], 0);
            let extra = req["@extra"].clone();
            let count = e.requests.len();
            e.update(&json!({"@type":"messages","@extra":extra,"messages":[]}));
            assert_eq!(e.requests.len(), count);
            assert!(!e.history.loading);
        }
    }
    #[test]
    fn search_jump_to_the_latest_page_keeps_live_updates() {
        let mut e = engine();
        e.chats.get_mut(&77).unwrap()["last"] = json!(42);
        e.history.detached = true;
        e.history.newer = true;
        e.jump_to_message(41);
        let extra = e.requests.last().unwrap()["@extra"].clone();
        e.update(&json!({"@type":"messages","@extra":extra,"messages":[
            {"id":42,"chat_id":77},{"id":41,"chat_id":77}]}));
        let page = e
            .flush()
            .into_iter()
            .find(|r| r["event"] == "history")
            .unwrap();
        assert_eq!(page["focus"], 41);
        assert_eq!(page["newer"], false);
        e.update(
            &json!({"@type":"updateNewMessage","message":{"id":43,"chat_id":77,
            "content":{"@type":"messageText","text":{"text":"new"}}}}),
        );
        assert!(e.history.rows.contains_key(&43));
        assert!(!e.history.detached);
    }

    #[test]
    fn jump_loads_context_and_latest_invalidates_pending_page() {
        let mut e = engine();
        e.jump_to_message(42);
        let req = e.requests.last().unwrap().clone();
        e.update(
            &json!({"@type":"messages","@extra":req["@extra"],"messages":[
            {"id":42,"chat_id":77,"content":{"@type":"messageText","text":{"text":"found"}}},
            {"id":41,"chat_id":77,"content":{"@type":"messageText","text":{"text":"context"}}}]}),
        );
        assert!(e.history.rows.contains_key(&42));
        assert!(e.history.rows.contains_key(&41));
        assert!(e.history.detached);
        assert_eq!(
            e.flush().iter().find(|v| v["event"] == "history").unwrap()["focus"],
            42
        );
        e.jump_to_message(20);
        let stale = e.requests.last().unwrap().clone();
        e.command(&json!({"cmd":"latest"}));
        e.update(&json!({"@type":"messages","@extra":stale["@extra"],"messages":[{"id":20,"chat_id":77}]}));
        assert!(!e.history.rows.contains_key(&20));
    }
    #[test]
    fn ignores_foreign_tokens_and_responses_after_background() {
        let mut e = engine();
        command(&mut e, "chatSearch", 5, "hello");
        let req = e.requests.last().unwrap().clone();
        command(&mut e, "chatSearchClose", 4, "");
        assert!(e.chat_search.loading);
        e.command(&json!({"cmd":"foreground","active":false}));
        result(&mut e, &req, json!([{"id":10,"chat_id":77}]), 0);
        assert!(e.chat_search.ids.is_empty());
    }
    #[test]
    fn secret_search_is_scoped_and_uses_string_cursor() {
        let mut e = engine();
        e.chats.get_mut(&77).unwrap()["secret"] = json!(9);
        command(&mut e, "chatSearch", 1, "secret");
        let req = e.requests.last().unwrap().clone();
        assert_eq!(ty(&req), "searchSecretMessages");
        assert_eq!(req["chat_id"], 77);
        assert_eq!(req["offset"], "");
        e.update(&json!({"@type":"foundMessages","@extra":req["@extra"],"messages":[{"id":10,"chat_id":88}],"next_offset":"cursor"}));
        assert!(e.chat_search.ids.is_empty());
        command(&mut e, "chatSearchStep", 1, "");
        let page = e.requests.last().unwrap().clone();
        assert_eq!(page["offset"], "cursor");
        assert_eq!(page["chat_id"], 77);
        command(&mut e, "chatSearchClose", 1, "");
        e.update(&json!({"@type":"foundMessages","@extra":page["@extra"],"messages":[{"id":11,"chat_id":77}],"next_offset":""}));
        assert!(e.chat_search.ids.is_empty());
        assert!(e.chat_search.secret_offset.is_empty());
    }
}
