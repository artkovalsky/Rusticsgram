use super::*;

#[cfg(test)]
mod invite_tests;
mod invites;
mod members;

#[derive(Default)]
pub(super) struct Community {
    session: i64,
    chat: i64,
    generation: u64,
    created: bool,
    access: Option<Access>,
    members: HashMap<i64, V>,
    contacts: Vec<i64>,
    invites: invites::Invites,
    pending: Option<Pending>,
}

enum Pending {
    Create(bool),
    Access(Option<V>),
    Invite(invites::Pending),
    MemberAccess(members::Page),
    Members(members::Page),
    CheckMember(V),
    ChangeMember,
    Contacts(String),
    Add,
}

#[derive(PartialEq)]
struct Access {
    owner: bool,
    rights: V,
    basic: bool,
    channel: bool,
    forum: bool,
}

impl Access {
    fn allows(&self, flag: &str) -> bool {
        self.owner || self.rights[flag] == true
    }

    fn read(chat: &V, group: &V) -> Option<Self> {
        let status = &group["status"];
        let owner = ty(status) == "chatMemberStatusCreator" && status["is_member"] == true;
        if !owner && ty(status) != "chatMemberStatusAdministrator" {
            return None;
        }
        let id = n(&group["id"]);
        let valid = match ty(group) {
            "supergroup" => {
                id == n(&chat["supergroup"])
                    && group["is_channel"] == chat["channel"]
                    && group["is_direct_messages_group"] != true
            }
            "basicGroup" => {
                id == n(&chat["basicGroup"])
                    && group["is_active"] == true
                    && n(&group["upgraded_to_supergroup_id"]) == 0
            }
            _ => false,
        };
        (id > 0 && valid).then(|| Self {
            owner,
            rights: status["rights"].clone(),
            basic: ty(group) == "basicGroup",
            channel: group["is_channel"] == true,
            forum: group["is_forum"] == true,
        })
    }
}

pub(super) fn may_manage(chat: &V, group: &V) -> bool {
    Access::read(chat, group).is_some()
}

impl Engine {
    // Drop even a confirmed change if the current account loses rights before
    // the final TDLib request. A new menu fetches a fresh membership snapshot.
    pub(super) fn community_role_update(&mut self, group: &V) {
        let Some(access) = self.community.access.as_ref() else {
            return;
        };
        let Some(chat) = self.chats.get(&self.chat) else {
            return;
        };
        let key = if access.basic {
            "basicGroup"
        } else {
            "supergroup"
        };
        if ty(group) == key
            && n(&group["id"]) == n(&chat[key])
            && Access::read(chat, group).as_ref() != Some(access)
        {
            self.community_event(json!({"kind":"rightsChanged"}));
            self.community = Default::default();
        }
    }

    fn community_send(&mut self, mut req: V, pending: Pending) {
        self.community_serial += 1;
        req["@extra"] = json!(["community", self.community_serial]);
        self.community.pending = Some(pending);
        self.send(req);
    }

    fn community_event(&mut self, mut data: V) {
        data["event"] = json!("community");
        data["session"] = json!(self.community.session);
        data["chat"] = json!(self.community.chat);
        self.events.push(data);
    }

    fn community_error(&mut self, message: &str) {
        self.community_event(json!({"kind":"error","text":message}));
    }

    fn community_access(&mut self, then: Option<V>) {
        if self.me <= 0 {
            return self.community_error("Профиль загружается. Попробуйте ещё раз.");
        }
        let Some(chat) = self.chats.get(&self.chat) else {
            return;
        };
        let req = if n(&chat["supergroup"]) > 0 {
            json!({"@type":"getSupergroup","supergroup_id":chat["supergroup"]})
        } else if n(&chat["basicGroup"]) > 0 {
            json!({"@type":"getBasicGroup","basic_group_id":chat["basicGroup"]})
        } else {
            return self.community_event(json!({"kind":"denied"}));
        };
        self.community_send(req, Pending::Access(then));
    }

    fn community_authorized(&mut self, group: &V, then: Option<V>) {
        let Some(chat) = self.chats.get(&self.chat) else {
            return;
        };
        let Some(access) = Access::read(chat, group) else {
            self.community.access = None;
            return self.community_event(json!({"kind":"denied"}));
        };
        let event = json!({"kind":"home","title":chat["title"],"channel":chat["channel"],
            "invite":access.allows("can_invite_users"),"restrict":access.allows("can_restrict_members"),
            "promote":access.allows("can_promote_members"),"owner":access.owner,
            "basic":access.basic});
        self.community.access = Some(access);
        if let Some(command) = then {
            self.community_dispatch(&command);
        } else {
            self.community_event(event);
        }
    }

    pub(super) fn community_command(&mut self, c: &V) {
        let session = n(&c["session"]);
        if session <= 0 || c["chat"].as_i64() != Some(self.chat) {
            return;
        }
        let action = s(&c["action"]);
        if action == "close" && self.community.session == session {
            self.community = Default::default();
            return;
        }
        if action == "open" && self.chat != 0 && self.community.pending.is_none() {
            self.community = Community {
                session,
                chat: self.chat,
                generation: self.generation,
                ..Default::default()
            };
            self.community_access(None);
            return;
        }
        if action == "create" && self.chat == 0 && self.community.pending.is_none() {
            if self.community.session == session && self.community.created {
                return;
            }
            self.community = Community {
                session,
                chat: self.chat,
                generation: self.generation,
                ..Default::default()
            };
            let title = s(&c["title"]).trim();
            let description = s(&c["description"]).trim();
            if !(1..=128).contains(&title.chars().count()) || title.contains(['\n', '\r']) {
                return self.community_error("Введите название до 128 символов в одну строку.");
            }
            if description.chars().count() > 255 {
                return self.community_error("Сократите описание до 255 символов.");
            }
            let Some(channel) = c["channel"].as_bool() else {
                return self.community_error("Выберите группу или канал.");
            };
            self.community_send(
                json!({"@type":"createNewSupergroupChat","title":title,
                "description":description,"is_channel":channel,"is_forum":false,
                "location":null,"message_auto_delete_time":0,"for_import":false}),
                Pending::Create(channel),
            );
            return;
        }
        if self.chat == 0
            || self.community.session != session
            || self.community.generation != self.generation
            || self.community.pending.is_some()
            || self.community.access.is_none()
        {
            return;
        }
        if action == "add" {
            if !self.community.contacts.contains(&n(&c["id"])) {
                return self.community_error("Выберите контакт из списка.");
            }
            self.community_access(Some(c.clone()));
        } else if members::is_change(action) {
            if !self.valid_member_change(c) {
                return self.community_error("Права недоступны. Обновите список участников.");
            }
            self.community_access(Some(c.clone()));
        } else if action.starts_with("invite") {
            self.community_access(Some(c.clone()));
        } else {
            self.community_dispatch(c);
        }
    }

    fn community_dispatch(&mut self, c: &V) {
        let action = s(&c["action"]);
        let Some(access) = self.community.access.as_ref() else {
            return;
        };
        if matches!(action, "links" | "requests" | "contacts" | "add")
            || action.starts_with("invite")
        {
            if self.me <= 0 || !access.allows("can_invite_users") {
                return self.community_error("Нет права приглашать участников.");
            }
            self.community.members.clear();
            if matches!(action, "contacts" | "add") {
                self.community.invites = Default::default();
                self.community_contacts(c);
            } else {
                self.community.contacts.clear();
                self.invite_command(c);
            }
        } else if action == "members" {
            self.community.invites = Default::default();
            self.community.contacts.clear();
            self.community_members(c);
        } else if members::is_change(action) {
            self.community_review_member(c);
        }
    }

    pub(super) fn community_response(&mut self, u: &V) {
        if u["@extra"][1].as_u64() != Some(self.community_serial)
            || self.community.chat != self.chat
            || self.community.generation != self.generation
            || self.auth != "Ready"
            || !self.foreground
        {
            return;
        }
        let Some(pending) = self.community.pending.take() else {
            return;
        };
        if ty(u) == "error" {
            return self.community_error(match s(&u["message"]) {
                "CHAT_ADMIN_REQUIRED"
                | "RIGHT_FORBIDDEN"
                | "USER_ADMIN_INVALID"
                | "CHAT_WRITE_FORBIDDEN" => "Недостаточно прав. Проверьте свою роль в чате.",
                "USER_PRIVACY_RESTRICTED" | "USER_NOT_MUTUAL_CONTACT" => {
                    "Добавить участника не удалось. Можно отправить ссылку-приглашение."
                }
                "INVITE_HASH_INVALID" | "INVITE_HASH_EXPIRED" => {
                    "Ссылка недоступна. Обновите список приглашений."
                }
                "CHANNELS_TOO_MUCH" | "USER_CHANNELS_TOO_MUCH" => {
                    "Достигнут лимит групп и каналов Telegram."
                }
                "USER_ALREADY_PARTICIPANT" => "Этот пользователь уже в чате.",
                "USERNAME_INVALID" | "USERNAME_NOT_OCCUPIED" => {
                    "Пользователь не найден. Проверьте имя."
                }
                _ if u["code"] == 429 => "Слишком много запросов. Повторите позже.",
                _ => "Telegram не выполнил запрос. Проверьте подключение и повторите попытку.",
            });
        }
        match pending {
            Pending::Access(then) => self.community_authorized(u, then),
            Pending::Invite(pending) => self.invite_response(pending, u),
            Pending::MemberAccess(page) => self.community_next_page(u, page),
            Pending::Members(page) => self.community_member_list(u, page),
            Pending::CheckMember(command) => self.community_change_member(&command, u),
            Pending::Contacts(query) => self.community_contact_list(u, query),
            Pending::Add
                if ty(u) == "failedToAddMembers"
                    && u["failed_to_add_members"]
                        .as_array()
                        .is_some_and(Vec::is_empty) =>
            {
                self.community.contacts.clear();
                self.community_event(json!({"kind":"done","text":"Участник добавлен."}));
            }
            Pending::Add => self.community_error(
                "Добавить участника не удалось. Можно отправить ссылку-приглашение.",
            ),
            Pending::ChangeMember if ty(u) == "ok" => {
                self.community.members.clear();
                self.community_event(json!({"kind":"done","text":"Изменения сохранены."}));
            }
            Pending::ChangeMember => self.community_error("Не удалось изменить права участника."),
            Pending::Create(channel)
                if ty(u) == "chat"
                    && n(&u["id"]) != 0
                    && ty(&u["type"]) == "chatTypeSupergroup"
                    && u["type"]["is_channel"] == channel =>
            {
                self.remember_chat(u);
                self.community.created = true;
                self.community_event(json!({"kind":"created","id":u["id"]}));
            }
            _ => self.community_error(
                "Не удалось создать чат. Проверьте подключение и повторите попытку.",
            ),
        }
    }
}
