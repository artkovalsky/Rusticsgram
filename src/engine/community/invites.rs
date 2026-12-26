use super::*;

#[derive(Default)]
pub(super) struct Invites {
    links: Vec<Link>,
    more: bool,
    page: u64,
    confirm: Option<(u64, u64)>,
    decision: Option<(u64, u64, bool)>,
    requests: Vec<Join>,
    requests_more: bool,
}

struct Link {
    id: u64,
    url: String,
    date: i64,
    data: V,
}

struct Join {
    id: u64,
    raw: V,
    offset: V,
}

pub(super) enum Pending {
    Links {
        append: bool,
    },
    Copy {
        id: u64,
    },
    Create,
    EditCheck {
        id: u64,
        name: String,
        expires: i64,
        limit: i64,
        approval: bool,
    },
    Edited {
        url: String,
    },
    RevokeCheck {
        id: u64,
        confirmed: bool,
    },
    Revoked {
        url: String,
    },
    Requests {
        append: bool,
        offset: V,
    },
    JoinCheck {
        id: u64,
        approve: bool,
    },
    JoinDone,
}

fn invite_url(value: &str) -> bool {
    let hash = [
        "https://t.me/+",
        "https://t.me/joinchat/",
        "https://telegram.me/joinchat/",
    ]
    .iter()
    .find_map(|prefix| value.strip_prefix(prefix));
    hash.is_some_and(|hash| {
        (1..=128).contains(&hash.len())
            && hash
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || c == b'_' || c == b'-')
    })
}

fn invite_form(c: &V, keep: Option<i64>) -> Option<(String, i64, i64, bool)> {
    let name = c["name"].as_str()?.trim();
    let seconds = c["seconds"].as_i64()?;
    let limit = c["limit"].as_i64()?;
    let approval = c["approval"].as_bool()?;
    if name.chars().count() > 32
        || name.chars().any(char::is_control)
        || !(0..=99999).contains(&limit)
        || (approval && limit != 0)
        || !(seconds == 0
            || (60..=31_536_000).contains(&seconds)
            || (seconds == -1 && keep.is_some()))
    {
        return None;
    }
    let expires = if seconds == -1 {
        keep?
    } else if seconds == 0 {
        0
    } else {
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .ok()?
            .as_secs() as i64;
        let expires = now.checked_add(seconds)?;
        if expires > i32::MAX as i64 {
            return None;
        }
        expires
    };
    Some((name.into(), expires, limit, approval))
}

fn active_link(u: &V, me: i64) -> bool {
    ty(u) == "chatInviteLink"
        && n(&u["creator_user_id"]) == me
        && u["is_revoked"] == false
        && invite_url(s(&u["invite_link"]))
        && u["is_primary"].is_boolean()
        && u["creates_join_request"].is_boolean()
        && u["name"].is_string()
        && u["expiration_date"].as_i64().is_some_and(|v| v >= 0)
        && u["member_limit"]
            .as_i64()
            .is_some_and(|v| (0..=99999).contains(&v))
}

fn verified<'a>(state: &'a Invites, id: u64, u: &V, me: i64) -> Option<&'a Link> {
    if !active_link(u, me) {
        return None;
    }
    state
        .links
        .iter()
        .find(|l| l.id == id && l.url == s(&u["invite_link"]))
}

fn unchanged(link: &Link, u: &V) -> bool {
    link.data["name"] == u["name"]
        && link.data["expires"] == u["expiration_date"]
        && link.data["limit"] == u["member_limit"]
        && link.data["approval"] == u["creates_join_request"]
        && link.data["primary"] == u["is_primary"]
        && link.data["special"] == json!(!u["subscription_pricing"].is_null())
}

impl Engine {
    pub(super) fn invite_command(&mut self, c: &V) {
        if s(&c["action"]) != "inviteConfirmRevoke" {
            self.community.invites.confirm = None;
        }
        if s(&c["action"]) != "inviteConfirmRequest" {
            self.community.invites.decision = None;
        }
        match s(&c["action"]) {
            "links" => {
                self.community.invites = Default::default();
                self.community_send(
                    json!({"@type":"getChatInviteLinks","chat_id":self.chat,
                    "creator_user_id":self.me,"is_revoked":false,"offset_date":0,
                    "offset_invite_link":"","limit":30}),
                    super::Pending::Invite(Pending::Links { append: false }),
                );
            }
            "requests" => {
                self.community.invites = Default::default();
                self.community_send(
                    json!({"@type":"getChatJoinRequests","chat_id":self.chat,
                    "invite_link":"","query":"","offset_request":null,"limit":30}),
                    super::Pending::Invite(Pending::Requests {
                        append: false,
                        offset: V::Null,
                    }),
                );
            }
            "inviteRequestsNext" => {
                let state = &self.community.invites;
                let Some(last) = state
                    .requests
                    .last()
                    .filter(|r| state.requests_more && Some(r.id) == c["id"].as_u64())
                else {
                    return self.community_error("Страница заявок устарела. Обновите список.");
                };
                let offset = last.raw.clone();
                self.community_send(
                    json!({"@type":"getChatJoinRequests","chat_id":self.chat,
                    "invite_link":"","query":"","offset_request":offset,"limit":30}),
                    super::Pending::Invite(Pending::Requests {
                        append: true,
                        offset,
                    }),
                );
            }
            "inviteNext" => {
                let state = &self.community.invites;
                let Some(last) = state
                    .links
                    .last()
                    .filter(|l| state.more && l.id == c["id"].as_u64().unwrap_or(0) && l.date > 0)
                else {
                    return self.community_error("Страница приглашений устарела. Обновите список.");
                };
                self.community_send(
                    json!({"@type":"getChatInviteLinks","chat_id":self.chat,
                    "creator_user_id":self.me,"is_revoked":false,"offset_date":last.date,
                    "offset_invite_link":last.url,"limit":30}),
                    super::Pending::Invite(Pending::Links { append: true }),
                );
            }
            "inviteCopy" => {
                let Some(link) = self
                    .community
                    .invites
                    .links
                    .iter()
                    .find(|l| Some(l.id) == c["id"].as_u64())
                else {
                    return self.community_error("Приглашение устарело. Обновите список.");
                };
                self.community_send(
                    json!({"@type":"getChatInviteLink","chat_id":self.chat,
                    "invite_link":link.url}),
                    super::Pending::Invite(Pending::Copy { id: link.id }),
                );
            }
            "inviteCreate" => {
                if self.community.invites.page == 0
                    || c["page"].as_u64() != Some(self.community.invites.page)
                {
                    return self.community_error("Страница приглашений устарела. Обновите список.");
                }
                let Some((name, expires, limit, approval)) = invite_form(c, None) else {
                    return self.community_error(
                        "Проверьте название, срок и лимит. Для заявок лимит должен быть выключен.",
                    );
                };
                self.community_send(json!({"@type":"createChatInviteLink","chat_id":self.chat,
                    "name":name,"expiration_date":expires,"member_limit":limit,"creates_join_request":approval}),
                    super::Pending::Invite(Pending::Create));
            }
            "inviteEdit" => {
                let Some(link) = self
                    .community
                    .invites
                    .links
                    .iter()
                    .find(|l| Some(l.id) == c["id"].as_u64() && l.data["editable"] == true)
                else {
                    return self.community_error("Эту ссылку нельзя изменить. Обновите список.");
                };
                let Some((name, expires, limit, approval)) =
                    invite_form(c, Some(n(&link.data["expires"])))
                else {
                    return self.community_error(
                        "Проверьте название, срок и лимит. Для заявок лимит должен быть выключен.",
                    );
                };
                self.community_send(
                    json!({"@type":"getChatInviteLink","chat_id":self.chat,
                    "invite_link":link.url}),
                    super::Pending::Invite(Pending::EditCheck {
                        id: link.id,
                        name,
                        expires,
                        limit,
                        approval,
                    }),
                );
            }
            "inviteRevoke" | "inviteConfirmRevoke" => {
                let id = c["id"].as_u64().unwrap_or(0);
                let confirmed = s(&c["action"]) == "inviteConfirmRevoke";
                if confirmed {
                    let ticket = c["ticket"].as_u64().map(|t| (id, t));
                    let stored = self.community.invites.confirm.take();
                    if ticket.is_none() || stored != ticket {
                        return self.community_error(
                            "Подтверждение устарело. Откройте приглашение снова.",
                        );
                    }
                }
                let Some(link) = self
                    .community
                    .invites
                    .links
                    .iter()
                    .find(|l| l.id == id && l.data["revocable"] == true)
                else {
                    return self.community_error("Эту ссылку нельзя отозвать. Обновите список.");
                };
                self.community_send(
                    json!({"@type":"getChatInviteLink","chat_id":self.chat,
                    "invite_link":link.url}),
                    super::Pending::Invite(Pending::RevokeCheck { id, confirmed }),
                );
            }
            "inviteApprove" | "inviteDecline" => {
                let id = c["id"].as_u64().unwrap_or(0);
                if !self.community.invites.requests.iter().any(|r| r.id == id) {
                    return self.community_error("Заявка устарела. Обновите список.");
                }
                let approve = s(&c["action"]) == "inviteApprove";
                let ticket = self.community_serial;
                self.community.invites.decision = Some((id, ticket, approve));
                self.community_event(json!({"kind":"inviteRequestConfirm","id":id,"ticket":ticket,"approve":approve}));
            }
            "inviteConfirmRequest" => {
                let id = c["id"].as_u64().unwrap_or(0);
                let approve = c["approve"].as_bool();
                let ticket = c["ticket"].as_u64();
                let stored = self.community.invites.decision.take();
                if approve.is_none()
                    || ticket.is_none()
                    || stored != Some((id, ticket.unwrap_or(0), approve.unwrap_or(false)))
                    || !self.community.invites.requests.iter().any(|r| r.id == id)
                {
                    return self
                        .community_error("Подтверждение заявки устарело. Откройте её снова.");
                }
                let offset = self
                    .community
                    .invites
                    .requests
                    .iter()
                    .find(|r| r.id == id)
                    .unwrap()
                    .offset
                    .clone();
                self.community_send(
                    json!({"@type":"getChatJoinRequests","chat_id":self.chat,
                    "invite_link":"","query":"","offset_request":offset,"limit":30}),
                    super::Pending::Invite(Pending::JoinCheck {
                        id,
                        approve: approve.unwrap_or(false),
                    }),
                );
            }
            _ => {}
        }
    }

    pub(super) fn invite_response(&mut self, pending: Pending, u: &V) {
        match pending {
            Pending::Links { append } => {
                if ty(u) != "chatInviteLinks" {
                    return self.community_error("Не удалось получить приглашения.");
                }
                if !append {
                    self.community.invites.links.clear();
                }
                let raw = array(&u["invite_links"]);
                let before = self.community.invites.links.len();
                let mut last_valid = false;
                for (index, link) in raw.iter().take(30).enumerate() {
                    let url = s(&link["invite_link"]);
                    last_valid = false;
                    if !active_link(link, self.me)
                        || self.community.invites.links.iter().any(|l| l.url == url)
                    {
                        continue;
                    }
                    last_valid = index < 30;
                    let id = 0;
                    let primary = link["is_primary"] == true;
                    let special = !link["subscription_pricing"].is_null();
                    let data = json!({"id":id,"name":link["name"],"primary":primary,
                        "special":special,"editable":!primary && !special,"revocable":!special,
                        "date":link["date"],"expires":link["expiration_date"],"limit":link["member_limit"],
                        "approval":link["creates_join_request"],"count":link["member_count"]});
                    self.community.invites.links.push(Link {
                        id,
                        url: url.into(),
                        date: n(&link["date"]),
                        data,
                    });
                }
                let state = &mut self.community.invites;
                state.more = raw.len() == 30
                    && last_valid
                    && state.links.len() > before
                    && state.links.last().is_some_and(|l| l.date > 0)
                    && n(&u["total_count"]) > state.links.len() as i64;
                let mut items = Vec::new();
                for (index, link) in state.links.iter_mut().enumerate() {
                    link.id = self.community_serial * 1_000_000 + index as u64;
                    link.data["id"] = json!(link.id);
                    items.push(link.data.clone());
                }
                let more = state.more;
                state.page = self.community_serial;
                self.community_event(
                    json!({"kind":"links","page":self.community_serial,"items":items,"more":more}),
                );
            }
            Pending::Copy { id } => {
                let Some(link) = verified(&self.community.invites, id, u, self.me) else {
                    return self.community_error("Приглашение устарело. Обновите список.");
                };
                self.community_event(json!({"kind":"inviteCopy","id":id,"url":link.url}));
            }
            Pending::Create => {
                self.community.invites.page = 0;
                if ty(u) != "chatInviteLink"
                    || n(&u["creator_user_id"]) != self.me
                    || u["is_revoked"] != false
                    || !invite_url(s(&u["invite_link"]))
                {
                    return self.community_error(
                        "Не удалось подтвердить создание. Обновите список приглашений.",
                    );
                }
                self.community.invites = Default::default();
                self.community_event(json!({"kind":"inviteCreated"}));
            }
            Pending::EditCheck {
                id,
                name,
                expires,
                limit,
                approval,
            } => {
                let Some(link) = verified(&self.community.invites, id, u, self.me)
                    .filter(|l| l.data["editable"] == true && unchanged(l, u))
                else {
                    return self.community_error("Приглашение изменилось. Обновите список.");
                };
                let url = link.url.clone();
                self.community.invites = Default::default();
                self.community_send(
                    json!({"@type":"editChatInviteLink","chat_id":self.chat,
                    "invite_link":url,"name":name,"expiration_date":expires,"member_limit":limit,
                    "creates_join_request":approval}),
                    super::Pending::Invite(Pending::Edited { url }),
                );
            }
            Pending::Edited { url } => {
                if ty(u) != "chatInviteLink"
                    || s(&u["invite_link"]) != url
                    || n(&u["creator_user_id"]) != self.me
                    || u["is_revoked"] != false
                {
                    return self
                        .community_error("Не удалось подтвердить изменение. Обновите список.");
                }
                self.community_event(json!({"kind":"inviteEdited"}));
            }
            Pending::RevokeCheck { id, confirmed } => {
                let Some(link) = verified(&self.community.invites, id, u, self.me)
                    .filter(|l| l.data["revocable"] == true && unchanged(l, u))
                else {
                    return self.community_error("Приглашение изменилось. Обновите список.");
                };
                if !confirmed {
                    let ticket = self.community_serial;
                    self.community.invites.confirm = Some((id, ticket));
                    return self.community_event(
                        json!({"kind":"inviteRevokeConfirm","id":id,"ticket":ticket}),
                    );
                }
                let url = link.url.clone();
                self.community.invites = Default::default();
                self.community_send(
                    json!({"@type":"revokeChatInviteLink","chat_id":self.chat,"invite_link":url}),
                    super::Pending::Invite(Pending::Revoked { url }),
                );
            }
            Pending::Revoked { url } => {
                if ty(u) != "chatInviteLinks"
                    || !array(&u["invite_links"]).iter().any(|l| {
                        ty(l) == "chatInviteLink"
                            && s(&l["invite_link"]) == url
                            && l["is_revoked"] == true
                    })
                {
                    return self.community_error("Не удалось подтвердить отзыв. Обновите список.");
                }
                self.community_event(json!({"kind":"inviteRevoked"}));
            }
            Pending::Requests { append, offset } => {
                if ty(u) != "chatJoinRequests" {
                    return self.community_error("Не удалось получить заявки.");
                }
                if !append {
                    self.community.invites.requests.clear();
                }
                let raw = array(&u["requests"]);
                let before = self.community.invites.requests.len();
                let mut last_valid = false;
                for (index, request) in raw.iter().take(30).enumerate() {
                    last_valid = false;
                    let user = n(&request["user_id"]);
                    if ty(request) != "chatJoinRequest"
                        || user <= 0
                        || n(&request["date"]) <= 0
                        || self
                            .community
                            .invites
                            .requests
                            .iter()
                            .any(|r| n(&r.raw["user_id"]) == user)
                    {
                        continue;
                    }
                    last_valid = index < 30;
                    self.community.invites.requests.push(Join {
                        id: 0,
                        raw: request.clone(),
                        offset: offset.clone(),
                    });
                }
                let state = &mut self.community.invites;
                state.requests_more = raw.len() == 30
                    && last_valid
                    && state.requests.len() > before
                    && n(&u["total_count"]) > state.requests.len() as i64;
                let mut items = Vec::new();
                for (index, join) in state.requests.iter_mut().enumerate() {
                    join.id = self.community_serial * 1_000_000 + index as u64;
                    let request = &join.raw;
                    let user = n(&request["user_id"]);
                    let name = self
                        .users
                        .get(&user)
                        .cloned()
                        .unwrap_or_else(|| format!("Пользователь #{user}"));
                    items.push(
                        json!({"id":join.id,"user":user,"name":name,"date":request["date"],
                        "bio":request["bio"]}),
                    );
                }
                let more = state.requests_more;
                self.community_event(json!({"kind":"requests","items":items,"more":more}));
            }
            Pending::JoinCheck { id, approve } => {
                let Some(join) = self.community.invites.requests.iter().find(|r| r.id == id) else {
                    return self.community_error("Заявка устарела. Обновите список.");
                };
                let user = n(&join.raw["user_id"]);
                let date = n(&join.raw["date"]);
                if ty(u) != "chatJoinRequests"
                    || !array(&u["requests"]).iter().any(|r| {
                        ty(r) == "chatJoinRequest"
                            && n(&r["user_id"]) == user
                            && n(&r["date"]) == date
                    })
                {
                    return self.community_error("Заявка изменилась. Обновите список.");
                }
                self.community.invites = Default::default();
                self.community_send(
                    json!({"@type":"processChatJoinRequest","chat_id":self.chat,
                    "user_id":user,"approve":approve}),
                    super::Pending::Invite(Pending::JoinDone),
                );
            }
            Pending::JoinDone => {
                if ty(u) != "ok" {
                    return self.community_error("Не удалось обработать заявку.");
                }
                self.community_event(json!({"kind":"inviteRequestDone"}));
            }
        }
    }
}
