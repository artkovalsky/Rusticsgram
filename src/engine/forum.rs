use super::*;
use std::collections::{BTreeMap, BTreeSet, VecDeque};

const TOPIC_LIMIT: usize = 512;

#[derive(Default)]
pub(super) struct Forum {
    topics: BTreeMap<i64, V>,
    selected: i64,
    cursor: (i64, i64, i64),
    loading: bool,
    more: bool,
    dirty: bool,
    error: bool,
    request: u64,
    can_manage: bool,
    count_requests: BTreeSet<i64>,
    page_updates: VecDeque<V>,
}

impl Engine {
    fn forum_count(&mut self, id: i64, retried: bool) {
        self.send(
            json!({"@type":"getForumTopic","chat_id":self.chat,"forum_topic_id":id,
            "@extra":["forumCount",self.generation,id,retried]}),
        );
    }

    pub(super) fn refresh_missing_topic_counts(&mut self) {
        if !self.foreground || self.history.seeking_unread {
            return;
        }
        let Some(forum) = &mut self.forum else { return };
        let mut missing = Vec::new();
        for (&id, topic) in &forum.topics {
            if (forum.selected == 0 || forum.selected == id)
                && topic["unread"].is_null()
                && forum.count_requests.insert(id)
            {
                missing.push(id);
            }
        }
        for id in missing {
            self.forum_count(id, false);
        }
    }

    pub(super) fn topic_id(&self) -> i64 {
        self.forum.as_ref().map_or(0, |forum| forum.selected)
    }

    pub(super) fn topic_key(&self) -> V {
        let id = self.topic_id();
        if id == 0 {
            V::Null
        } else {
            json!({"@type":"messageTopicForum","forum_topic_id":id})
        }
    }

    pub(super) fn matches_topic(&self, topic: &V) -> bool {
        self.forum.is_none()
            || (self.topic_id() != 0
                && ty(topic) == "messageTopicForum"
                && n(&topic["forum_topic_id"]) == self.topic_id())
    }

    pub(super) fn topic_read_only(&self, topic: &V) -> bool {
        topic["closed"] == true
            && topic["owned"] != true
            && !self.forum.as_ref().is_some_and(|forum| forum.can_manage)
    }

    pub(super) fn update_forum_member(&mut self, group: &V) {
        if self.chat == 0 || n(&self.chats[&self.chat]["supergroup"]) != n(&group["id"]) {
            return;
        }
        if let Some(chat) = self.chats.get_mut(&self.chat) {
            let direct = group["is_direct_messages_group"] == true;
            if direct != (chat["direct"] == true) {
                chat["direct"] = json!(direct);
                self.dirty_history = true;
            }
        }
        let Some(forum) = &mut self.forum else { return };
        let status = &group["status"];
        forum.can_manage = ty(status) == "chatMemberStatusCreator"
            || status["rights"]["can_manage_topics"] == true;
        self.dirty_history |= forum.selected != 0;
    }

    pub(super) fn forum_page(&mut self, refresh: bool) {
        let Some(forum) = &mut self.forum else { return };
        if forum.selected != 0 || forum.loading || (!refresh && !forum.more) {
            return;
        }
        forum.loading = true;
        forum.page_updates.clear();
        forum.error = false;
        forum.dirty = true;
        forum.request += 1;
        let cursor = if refresh { (0, 0, 0) } else { forum.cursor };
        let request = forum.request;
        self.send(json!({"@type":"getForumTopics","chat_id":self.chat,"query":"","icon_custom_emoji_id":"0",
            "exclude_open":false,"exclude_closed":false,"offset_date":cursor.0,"offset_message_id":cursor.1,
            "offset_forum_topic_id":cursor.2,"limit":48,"@extra":["forumPage",self.generation,request,refresh]}));
    }

    pub(super) fn forum_response(&mut self, value: &V) {
        let extra = &value["@extra"];
        if n(&extra[1]) != self.generation as i64 || self.chat == 0 {
            return;
        }
        if extra[0] == "forumCheck" {
            self.checking_forum = false;
            match ty(value) {
                "supergroup" if value["is_forum"] == true => {
                    self.forum = Some(Forum::default());
                    self.update_forum_member(value);
                    self.forum_page(true);
                }
                "supergroup" => {
                    self.update_forum_member(value);
                    self.open_history(extra[2] == true);
                }
                _ => {
                    self.error("Не удалось открыть группу. Попробуйте ещё раз.");
                    self.leave();
                }
            }
            self.global_forum_checked();
            return;
        }
        let Some(forum) = &mut self.forum else { return };
        if extra[0] == "forumCount" {
            let id = n(&extra[2]);
            forum.count_requests.remove(&id);
            let mut repeat = false;
            if let Some(topic) = forum.topics.get_mut(&id) {
                if ty(value) == "forumTopic" {
                    if n(&value["last_message"]["id"]) >= n(&topic["last"])
                        && n(&value["last_read_inbox_message_id"]) >= n(&topic["read"])
                    {
                        topic["unread"] = value["unread_count"].clone();
                        topic["read"] = value["last_read_inbox_message_id"].clone();
                        topic["last"] = json!(n(&value["last_message"]["id"]));
                        if forum.selected == id {
                            self.history.read = self.history.read.max(n(&topic["read"]));
                            self.dirty_history = true;
                        }
                    } else if extra[3] != true && topic["unread"].is_null() && self.foreground {
                        repeat = forum.count_requests.insert(id);
                    }
                }
                forum.dirty = true;
            }
            if repeat {
                self.forum_count(id, true);
            }
            return;
        }
        if n(&extra[2]) != forum.request as i64 || !forum.loading {
            return;
        }
        forum.loading = false;
        forum.dirty = true;
        let updates = std::mem::take(&mut forum.page_updates);
        if ty(value) != "forumTopics" {
            forum.error = true;
            return;
        }
        let refresh = extra[3] == true;
        let requested_cursor = if refresh { (0, 0, 0) } else { forum.cursor };
        if refresh {
            forum.topics.clear();
        }
        for item in array(&value["topics"]) {
            let info = &item["info"];
            let id = n(&info["forum_topic_id"]);
            if id <= 0
                || info["is_hidden"] == true
                || (forum.topics.len() >= TOPIC_LIMIT && !forum.topics.contains_key(&id))
            {
                continue;
            }
            let order = n(&item["order"]);
            forum.topics.insert(id, json!({"id":id,"title":clip(s(&info["name"]),128),"closed":info["is_closed"]==true,
                "owned":info["is_outgoing"]==true,"icon":n(&info["icon"]["custom_emoji_id"]).to_string(),
                "pinned":item["is_pinned"]==true,"order":order,"activity":order >> 32,"unread":n(&item["unread_count"]),
                "outbox":n(&item["last_read_outbox_message_id"]),"read":n(&item["last_read_inbox_message_id"]),
                "last":n(&item["last_message"]["id"])}));
        }
        forum.cursor = (
            n(&value["next_offset_date"]),
            n(&value["next_offset_message_id"]),
            n(&value["next_offset_forum_topic_id"]),
        );
        forum.more = forum.topics.len() < TOPIC_LIMIT
            && forum.cursor.2 > 0
            && forum.cursor != requested_cursor;
        for update in updates {
            if ty(&update) == "message" {
                self.forum_message(&update);
            } else {
                self.update_forum(&update);
            }
        }
    }

    pub(super) fn open_topic(&mut self, id: i64) {
        self.open_topic_with_unread(id, false);
    }

    pub(super) fn open_topic_with_unread(&mut self, id: i64, open_unread: bool) {
        self.clear_chat_search();
        self.clear_shared_media();
        self.selection = None;
        let Some(forum) = &mut self.forum else { return };
        let Some(topic) = forum.topics.get(&id) else {
            return;
        };
        self.history = History {
            read: n(&topic["read"]),
            ..Default::default()
        };
        forum.selected = id;
        forum.loading = false;
        forum.page_updates.clear();
        forum.count_requests.clear();
        self.clear_message_actions();
        self.generation += 1;
        if !open_unread || !self.seek_unread() {
            self.history_page(0);
            self.refresh_missing_topic_counts();
        }
        self.dirty_history = true;
    }

    pub(super) fn global_topic(&mut self, value: &V) -> bool {
        let info = &value["info"];
        let id = n(&info["forum_topic_id"]);
        let Some(forum) = &mut self.forum else {
            return false;
        };
        if id <= 0 || info["is_hidden"] == true {
            return false;
        }
        if forum.topics.len() >= TOPIC_LIMIT && !forum.topics.contains_key(&id) {
            if let Some(victim) = forum.topics.keys().next().copied() {
                forum.topics.remove(&victim);
            }
        }
        forum.topics.insert(
            id,
            json!({"id":id,"title":clip(s(&info["name"]),128),
            "closed":info["is_closed"]==true,"owned":info["is_outgoing"]==true,
            "read":n(&value["last_read_inbox_message_id"]),"unread":value["unread_count"],
            "last":n(&value["last_message"]["id"]),"outbox":n(&value["last_read_outbox_message_id"])}),
        );
        self.open_topic(id);
        true
    }

    pub(super) fn apply_unread_topic(&mut self, value: &V) -> bool {
        if n(&value["info"]["chat_id"]) != self.chat {
            return false;
        }
        let Some(topic) = self
            .forum
            .as_mut()
            .and_then(|f| f.topics.get_mut(&n(&value["info"]["forum_topic_id"])))
        else {
            return false;
        };
        let read = n(&value["last_read_inbox_message_id"]);
        if read >= n(&topic["read"]) && n(&value["last_message"]["id"]) >= n(&topic["last"]) {
            topic["read"] = json!(read);
            topic["unread"] = value["unread_count"].clone();
            topic["last"] = json!(n(&value["last_message"]["id"]));
        }
        true
    }

    pub(super) fn back_from_topic(&mut self) -> bool {
        self.clear_chat_search();
        self.clear_shared_media();
        self.selection = None;
        let Some(forum) = &mut self.forum else {
            return false;
        };
        if forum.selected == 0 {
            return false;
        }
        forum.selected = 0;
        forum.count_requests.clear();
        forum.dirty = true;
        self.clear_message_actions();
        self.generation += 1;
        self.history = History::default();
        self.dirty_history = false;
        self.cancel_media();
        self.forum_page(true);
        true
    }

    pub(super) fn topic_snapshot(&self) -> Option<&V> {
        self.forum
            .as_ref()
            .and_then(|forum| forum.topics.get(&forum.selected))
    }

    pub(super) fn update_forum(&mut self, update: &V) {
        let info = &update["info"];
        let is_info = ty(update) == "updateForumTopicInfo";
        let data = if is_info { info } else { update };
        if n(&data["chat_id"]) != self.chat {
            return;
        }
        let Some(forum) = &mut self.forum else { return };
        if forum.loading {
            forum.record_page_update(if is_info { update.clone() } else {
                json!({"@type":"updateForumTopic","chat_id":data["chat_id"],"forum_topic_id":data["forum_topic_id"],
                    "is_pinned":data["is_pinned"],"last_read_outbox_message_id":data["last_read_outbox_message_id"],
                    "last_read_inbox_message_id":data["last_read_inbox_message_id"],"unread_count":data["unread_count"]})
            });
        }
        let id = n(&data["forum_topic_id"]);
        if is_info && data["is_hidden"] == true {
            forum.topics.remove(&id);
            if forum.selected == 0 {
                forum.dirty = true;
            } else if forum.selected == id {
                self.back_from_topic();
            }
            return;
        }
        let Some(topic) = forum.topics.get_mut(&id) else {
            return;
        };
        let mut refresh_count = false;
        if is_info {
            topic["title"] = json!(clip(s(&data["name"]), 128));
            topic["closed"] = json!(data["is_closed"] == true);
            topic["owned"] = json!(data["is_outgoing"] == true);
            topic["icon"] = json!(n(&data["icon"]["custom_emoji_id"]).to_string());
        } else {
            let old_read = n(&topic["read"]);
            topic["pinned"] = json!(data["is_pinned"] == true);
            topic["outbox"] =
                json!(n(&topic["outbox"]).max(n(&data["last_read_outbox_message_id"])));
            topic["read"] = json!(old_read.max(n(&data["last_read_inbox_message_id"])));
            if let Some(unread) = data["unread_count"].as_i64() {
                topic["unread"] = json!(unread);
            } else if n(&topic["last"]) > 0 && n(&topic["read"]) >= n(&topic["last"]) {
                topic["unread"] = json!(0);
            } else if n(&topic["read"]) > old_read {
                topic["unread"] = V::Null;
                refresh_count = self.foreground && forum.count_requests.insert(id);
            }
            if forum.selected == id {
                self.history.read = self.history.read.max(n(&topic["read"]));
            }
        }
        if forum.selected == id {
            self.dirty_history = true;
        } else if forum.selected == 0 {
            forum.dirty = true;
        }
        if refresh_count {
            self.forum_count(id, false);
        }
    }

    pub(super) fn forum_message(&mut self, message: &V) {
        let topic = &message["topic_id"];
        if n(&message["chat_id"]) != self.chat
            || ty(topic) != "messageTopicForum"
            || !message["sending_state"].is_null()
        {
            return;
        }
        let Some(forum) = &mut self.forum else { return };
        if forum.loading {
            forum.record_page_update(
                json!({"@type":"message","chat_id":message["chat_id"],"topic_id":topic,
                "id":message["id"],"date":message["date"],"is_outgoing":message["is_outgoing"]}),
            );
        }
        let Some(topic) = forum.topics.get_mut(&n(&topic["forum_topic_id"])) else {
            return;
        };
        let id = n(&message["id"]);
        if id <= n(&topic["last"]) {
            return;
        }
        topic["last"] = json!(id);
        topic["activity"] = json!(n(&topic["activity"]).max(n(&message["date"])));
        if message["is_outgoing"] != true && id > n(&topic["read"]) {
            if let Some(unread) = topic["unread"].as_i64() {
                topic["unread"] = json!(unread.saturating_add(1));
            }
        }
        if forum.selected == 0 {
            forum.dirty = true;
        } else if forum.selected == n(&topic["id"]) {
            // A detached window skips the new row, but still shows its unread count.
            self.dirty_history = true;
        }
    }

    pub(super) fn flush_forum(&mut self) {
        let Some(forum) = &mut self.forum else { return };
        if forum.selected != 0 || !std::mem::take(&mut forum.dirty) {
            return;
        }
        let mut topics: Vec<_> = forum.topics.values().collect();
        topics.sort_by_key(|topic| {
            use std::cmp::Reverse;
            let pinned = topic["pinned"] == true;
            (
                !pinned,
                Reverse(if pinned { 0 } else { n(&topic["activity"]) }),
                Reverse(if pinned { 0 } else { n(&topic["last"]) }),
                Reverse(n(&topic["order"])),
            )
        });
        self.events.push(json!({"event":"forum","chat":self.chat,"title":self.chats[&self.chat]["title"],
            "generation":self.generation,"items":topics,"loading":forum.loading,"more":forum.more,"failed":forum.error}));
    }
}

impl Forum {
    fn record_page_update(&mut self, update: V) {
        if self.page_updates.len() == 512 {
            self.page_updates.pop_front();
        }
        self.page_updates.push_back(update);
    }
}
