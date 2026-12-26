use super::*;

impl Engine {
    pub(super) fn profile_open(&mut self, token: i64) {
        if self.chat == 0 {
            self.send(
                json!({"@type":"getMe","@extra":["profileSelf",self.generation,0,"User",token]}),
            );
        } else {
            self.send(json!({"@type":"getChat","chat_id":self.chat,
                "@extra":["profileChat",self.generation,self.chat,"",token]}));
        }
    }

    pub(super) fn profile_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        if n(&extra[1]) != self.generation as i64 || n(&extra[2]) != self.chat || ty(u) == "error" {
            return;
        }
        let tag = s(&extra[0]);
        let token = n(&extra[4]);
        if tag == "profileChat" {
            if ty(u) != "chat" || n(&u["id"]) != self.chat {
                return;
            }
            let t = &u["type"];
            let (kind, id) = match ty(t) {
                "chatTypePrivate" | "chatTypeSecret" => ("User", n(&t["user_id"])),
                "chatTypeBasicGroup" => ("BasicGroup", n(&t["basic_group_id"])),
                "chatTypeSupergroup" => ("Supergroup", n(&t["supergroup_id"])),
                _ => return,
            };
            if id == 0 {
                return;
            }
            let field = match kind {
                "User" => "user_id",
                "BasicGroup" => "basic_group_id",
                _ => "supergroup_id",
            };
            for full in [false, true] {
                let mut req = json!({"@type":format!("get{}{}",kind,if full {"FullInfo"} else {""}),
                    "@extra":[if full {"profileFull"} else {"profileBase"},self.generation,self.chat,kind,token]});
                req[field] = json!(id);
                self.send(req);
            }
            return;
        }
        let kind = s(&extra[3]);
        let mut out = json!({"event":"profile","chat":self.chat,"token":token});
        if tag == "profileSelf" && ty(u) == "user" {
            self.send(json!({"@type":"getUserFullInfo","user_id":u["id"],"@extra":["profileFull",self.generation,0,"User",token]}));
            out["avatar"] = json!(s(&u["profile_photo"]["minithumbnail"]["data"]));
        }
        if matches!(tag, "profileBase" | "profileSelf") {
            let names = array(&u["usernames"]["active_usernames"]);
            out["username"] = json!(names.first().map_or("", s));
            if kind == "User" {
                out["name"] = json!(clip(
                    format!("{} {}", s(&u["first_name"]), s(&u["last_name"])).trim(),
                    128
                ));
                let status = if ty(&u["type"]) == "userTypeBot" {
                    "бот"
                } else {
                    match ty(&u["status"]) {
                        "userStatusOnline" => "в сети",
                        "userStatusRecently" => "был(а) недавно",
                        "userStatusLastWeek" => "был(а) на этой неделе",
                        "userStatusLastMonth" => "был(а) в этом месяце",
                        _ => "",
                    }
                };
                out["status"] = json!(status);
            } else {
                out["manage"] = json!(self
                    .chats
                    .get(&self.chat)
                    .is_some_and(|chat| community::may_manage(chat, u)));
                if n(&u["member_count"]) > 0 {
                    out["status"] = json!(format!("Участников: {}", n(&u["member_count"])));
                }
            }
        } else if tag == "profileFull" {
            out["description"] = json!(clip(
                if kind == "User" {
                    s(&u["bio"]["text"])
                } else {
                    s(&u["description"])
                },
                4096
            ));
            if n(&u["member_count"]) > 0 {
                out["status"] = json!(format!("Участников: {}", n(&u["member_count"])));
            }
        } else {
            return;
        }
        self.events.push(out);
    }
}
