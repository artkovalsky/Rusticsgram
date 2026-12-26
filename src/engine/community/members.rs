use super::*;

const PAGE_SIZE: usize = 50;

pub(super) struct Page {
    filter: String,
    query: String,
    offset: usize,
}

// Keep the set of writable fields tied to chatAdministratorRights in the bundled TDLib.
const RIGHTS: &[&str] = &[
    "can_manage_chat",
    "can_change_info",
    "can_post_messages",
    "can_edit_messages",
    "can_delete_messages",
    "can_invite_users",
    "can_restrict_members",
    "can_pin_messages",
    "can_manage_topics",
    "can_promote_members",
    "can_manage_video_chats",
    "can_post_stories",
    "can_edit_stories",
    "can_delete_stories",
    "can_manage_direct_messages",
    "can_manage_tags",
    "can_send_welcome_messages",
    "is_anonymous",
];

impl Access {
    fn new_status(&self, c: &V, old: &V) -> Option<V> {
        let banned = ty(old) == "chatMemberStatusBanned";
        match s(&c["action"]) {
            "demote" if self.promote(old) && ty(old) == "chatMemberStatusAdministrator" => {
                return Some(json!({"@type":"chatMemberStatusMember","member_until_date":0}))
            }
            "ban" if self.restrict(old) && !banned && !self.basic => {
                return Some(json!({"@type":"chatMemberStatusBanned","banned_until_date":0}))
            }
            "unban" if self.restrict(old) && banned => {
                return Some(json!({"@type":"chatMemberStatusLeft"}))
            }
            "remove" if self.restrict(old) && !banned => {
                return Some(json!({"@type":"chatMemberStatusLeft"}))
            }
            "promote" if self.promote(old) => {}
            _ => return None,
        }
        let allowed = self.grantable();
        let selected = c["rights"].as_array()?;
        if selected.is_empty()
            || selected.len() > allowed.len()
            || selected.iter().any(|key| !allowed.contains(&s(key)))
            || (self.basic && allowed.iter().any(|key| !selected.iter().any(|v| v == key)))
        {
            return None;
        }
        let mut rights = json!({"@type":"chatAdministratorRights"});
        for &key in RIGHTS {
            let enabled = if self.basic {
                allowed.contains(&key)
            } else if key == "can_manage_chat" {
                true
            } else if !allowed.contains(&key) {
                old["rights"][key] == true
            } else {
                selected.iter().any(|v| v == key)
            };
            rights[key] = json!(enabled);
        }
        Some(json!({"@type":"chatMemberStatusAdministrator","rights":rights}))
    }

    fn grantable(&self) -> Vec<&'static str> {
        RIGHTS
            .iter()
            .copied()
            .filter(|key| {
                self.allows(key)
                    && match *key {
                        "can_post_messages"
                        | "can_edit_messages"
                        | "can_manage_direct_messages" => self.channel,
                        "can_pin_messages" | "can_manage_tags" => !self.channel,
                        "can_manage_topics" => self.forum,
                        "is_anonymous" => !self.channel && !self.basic,
                        "can_manage_chat"
                        | "can_promote_members"
                        | "can_post_stories"
                        | "can_edit_stories"
                        | "can_delete_stories" => !self.basic,
                        _ => true,
                    }
            })
            .collect()
    }

    fn promote(&self, status: &V) -> bool {
        (self.owner || !self.basic && self.allows("can_promote_members"))
            && match ty(status) {
                "chatMemberStatusMember" => true,
                "chatMemberStatusAdministrator" => status["can_be_edited"] == true,
                _ => false,
            }
    }

    fn restrict(&self, status: &V) -> bool {
        self.allows("can_restrict_members")
            && match ty(status) {
                "chatMemberStatusMember" | "chatMemberStatusBanned" => true,
                "chatMemberStatusRestricted" => status["is_member"] == true,
                _ => false,
            }
    }
}

pub(super) fn is_change(action: &str) -> bool {
    matches!(action, "promote" | "demote" | "ban" | "unban" | "remove")
}

impl Engine {
    pub(super) fn valid_member_change(&self, c: &V) -> bool {
        let id = n(&c["id"]);
        let (Some(access), Some(old)) = (&self.community.access, self.community.members.get(&id))
        else {
            return false;
        };
        id != self.me && access.new_status(c, old).is_some()
    }

    pub(super) fn community_review_member(&mut self, c: &V) {
        if !self.valid_member_change(c) {
            return self.community_error("Права изменились. Обновите список участников.");
        }
        self.community_send(
            json!({"@type":"getChatMember","chat_id":self.chat,
            "member_id":{"@type":"messageSenderUser","user_id":c["id"]}}),
            Pending::CheckMember(c.clone()),
        );
    }

    pub(super) fn community_change_member(&mut self, c: &V, u: &V) {
        let id = n(&c["id"]);
        let old = &u["status"];
        if ty(u) != "chatMember"
            || ty(&u["member_id"]) != "messageSenderUser"
            || n(&u["member_id"]["user_id"]) != id
            || id == self.me
            || self.community.members.get(&id) != Some(old)
        {
            return self.community_error("Участник или его права изменились. Обновите список.");
        }
        let Some(status) = self
            .community
            .access
            .as_ref()
            .and_then(|a| a.new_status(c, old))
        else {
            return self.community_error("Недостаточно прав для этого действия.");
        };
        self.community_send(
            json!({"@type":"setChatMemberStatus","chat_id":self.chat,
            "member_id":{"@type":"messageSenderUser","user_id":id},"status":status}),
            Pending::ChangeMember,
        );
    }

    pub(super) fn community_members(&mut self, c: &V) {
        let Some(access) = self.community.access.as_ref() else {
            return;
        };
        let filter = s(&c["filter"]);
        let kind = match filter {
            "" | "members" => "chatMembersFilterMembers",
            "admins" => "chatMembersFilterAdministrators",
            "banned" if !access.basic && access.allows("can_restrict_members") => {
                "chatMembersFilterBanned"
            }
            _ => return self.community_error("Список недоступен."),
        };
        let query = clip(s(&c["query"]).trim(), 128);
        let offset = n(&c["offset"]);
        if !(0..=i32::MAX as i64).contains(&offset)
            || offset % PAGE_SIZE as i64 != 0
            || (access.basic && offset >= 200)
            || (filter == "admins" && !query.is_empty() && offset > 0 && !access.basic)
        {
            return self.community_error("Обновите список участников.");
        }
        let page = Page {
            filter: filter.into(),
            query,
            offset: offset as usize,
        };
        if offset > 0 && !access.basic {
            self.community_send(
                json!({"@type":"getSupergroupFullInfo",
                "supergroup_id":self.chats[&self.chat]["supergroup"]}),
                Pending::MemberAccess(page),
            );
        } else {
            let limit = if access.basic { 200 } else { PAGE_SIZE };
            self.community_send(
                json!({"@type":"searchChatMembers","chat_id":self.chat,
                "query":page.query,"limit":limit,"filter":{"@type":kind}}),
                Pending::Members(page),
            );
        }
    }

    pub(super) fn community_next_page(&mut self, u: &V, page: Page) {
        if ty(u) != "supergroupFullInfo" || u["can_get_members"] != true {
            return self
                .community_error("Telegram ограничил просмотр списка. Попробуйте поиск по имени.");
        }
        // Match the filters TDLib uses internally for searchChatMembers on page one.
        let filter = match page.filter.as_str() {
            "admins" => json!({"@type":"supergroupMembersFilterAdministrators"}),
            "banned" => json!({"@type":"supergroupMembersFilterBanned","query":page.query}),
            _ => json!({"@type":"supergroupMembersFilterSearch","query":page.query}),
        };
        self.community_send(json!({"@type":"getSupergroupMembers","supergroup_id":self.chats[&self.chat]["supergroup"],
            "offset":page.offset,"limit":PAGE_SIZE,"filter":filter}),Pending::Members(page));
    }

    pub(super) fn community_member_list(&mut self, u: &V, page: Page) {
        if ty(u) != "chatMembers" {
            return self.community_error("Не удалось получить список участников.");
        }
        let Some(access) = self.community.access.as_ref() else {
            return;
        };
        self.community.members.clear();
        let mut items = Vec::new();
        let rows = array(&u["members"]);
        let start = if access.basic { page.offset } else { 0 };
        for row in rows.iter().skip(start).take(PAGE_SIZE) {
            let id = n(&row["member_id"]["user_id"]);
            if ty(&row["member_id"]) != "messageSenderUser" || id <= 0 {
                continue;
            }
            let status = &row["status"];
            let name = self.users.get(&id).map(String::as_str).unwrap_or("");
            let member = json!({"id":id,"name":name,"role":ty(status),"self":id==self.me,
                "rights":status["rights"],"promote":id!=self.me && access.promote(status),
                "restrict":id!=self.me && access.restrict(status)});
            items.push(member);
            self.community.members.insert(id, status.clone());
        }
        let total = n(&u["total_count"]);
        let more = if access.basic {
            rows.len() > page.offset + PAGE_SIZE
        } else {
            rows.len() == PAGE_SIZE
                && total > (page.offset + PAGE_SIZE) as i64
                && (page.filter != "admins" || page.query.is_empty())
        };
        self.community_event(
            json!({"kind":"members","items":items,"total":total,"offset":page.offset,"pageSize":PAGE_SIZE,"more":more,
            "filter":page.filter,"query":page.query,"basic":access.basic,"grantable":access.grantable()}),
        );
    }
}

impl Engine {
    pub(super) fn community_contacts(&mut self, c: &V) {
        if c["action"] == "add" {
            let id = n(&c["id"]);
            if id <= 0 || id == self.me || !self.community.contacts.contains(&id) {
                return self.community_error("Выберите контакт из списка.");
            }
            self.community_send(
                json!({"@type":"addChatMember","chat_id":self.chat,
                "user_id":id,"forward_limit":0}),
                Pending::Add,
            );
            return;
        }
        let query = clip(s(&c["query"]).trim(), 128);
        let req = if let Some(username) = query.strip_prefix('@') {
            if !(1..=32).contains(&username.len())
                || !username
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'_')
            {
                return self.community_error("Проверьте имя пользователя.");
            }
            json!({"@type":"searchPublicChat","username":username})
        } else {
            json!({"@type":"searchContacts","query":query,"limit":50})
        };
        self.community_send(req, Pending::Contacts(query));
    }

    pub(super) fn community_contact_list(&mut self, u: &V, query: String) {
        let mut items = Vec::new();
        self.community.contacts.clear();
        if query.starts_with('@') && ty(u) == "chat" {
            let id = n(&u["type"]["user_id"]);
            if ty(&u["type"]) == "chatTypePrivate" && id > 0 && id != self.me {
                self.community.contacts.push(id);
                items.push(json!({"id":id,"name":clip(s(&u["title"]),128)}));
            }
        } else if !query.starts_with('@') && ty(u) == "users" {
            for row in array(&u["user_ids"]).iter().take(50) {
                let id = n(row);
                if id <= 0 || id == self.me {
                    continue;
                }
                let name = self.users.get(&id).map(String::as_str).unwrap_or("");
                self.community.contacts.push(id);
                items.push(json!({"id":id,"name":name}));
            }
        } else {
            return self.community_error("Не удалось получить контакты.");
        }
        self.community_event(json!({"kind":"contacts","items":items,"query":query,
            "total":n(&u["total_count"])}));
    }
}
