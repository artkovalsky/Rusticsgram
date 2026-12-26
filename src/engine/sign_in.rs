use super::*;
use qrcodegen::{QrCode, QrCodeEcc};

// Only the modules cross the Android boundary. Keep the short-lived login URL
// out of messages, settings and the native client's cached authorization event.
fn qr_rows(link: &str) -> Option<Vec<String>> {
    let token = link.strip_prefix("tg://login?token=")?;
    if token.is_empty()
        || token.len() > 512
        || !token
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'='))
    {
        return None;
    }
    let code = QrCode::encode_text(link, QrCodeEcc::Medium).ok()?;
    Some(
        (0..code.size())
            .map(|y| {
                (0..code.size())
                    .map(|x| if code.get_module(x, y) { '1' } else { '0' })
                    .collect()
            })
            .collect(),
    )
}

#[derive(Default)]
pub(super) struct SignIn {
    revision: u64,
    request: u64,
    pending: bool,
    cancel_checked: bool,
    terms_available: bool,
    minimum_age: i64,
}

impl Engine {
    // Called only when td_receive has returned an empty queue, not merely
    // when the transport has reached its per-step update limit.
    pub fn td_queue_drained(&mut self) {
        if !std::mem::take(&mut self.sign_in.cancel_checked) || !self.sign_in.pending {
            return;
        }
        if self.closed
            || !self.foreground
            || !matches!(
                self.auth.as_str(),
                "WaitOtherDeviceConfirmation" | "WaitRegistration"
            )
        {
            self.sign_in.pending = false;
            return;
        }
        self.sign_in.request += 1;
        self.send(json!({"@type":"logOut","@extra":["signIn",
            self.sign_in.revision,self.sign_in.request,"cancelLogin"]}));
    }

    pub(super) fn sign_in_prompt(&mut self, a: &V) {
        self.sign_in.revision += 1;
        self.sign_in.pending = false;
        self.sign_in.cancel_checked = false;
        self.sign_in.terms_available = false;
        self.sign_in.minimum_age = 0;
        let mut event = json!({"event":"auth","stage":self.auth,"revision":self.sign_in.revision,
            "hint":s(&a["password_hint"]),"method":ty(&a["code_info"]["type"]),
            "email":s(&a["code_info"]["email_address_pattern"])});
        if self.auth == "WaitOtherDeviceConfirmation" {
            event["qr"] = json!(qr_rows(s(&a["link"])));
        } else if self.auth == "WaitRegistration" {
            let terms = &a["terms_of_service"];
            let formatted = &terms["text"];
            let mut text = s(&formatted["text"]).to_owned();
            // TDLib omits an absent optional object, e.g. when Telegram
            // sends auth.authorizationSignUpRequired without terms.
            self.sign_in.terms_available = terms.is_null() || !text.trim().is_empty();
            self.sign_in.minimum_age = n(&terms["min_user_age"]).max(0);
            for entity in array(&formatted["entities"]) {
                let url = s(&entity["type"]["url"]);
                if ty(&entity["type"]) == "textEntityTypeTextUrl"
                    && !url.is_empty()
                    && !text.contains(url)
                {
                    text.push('\n');
                    text.push_str(url);
                }
            }
            if terms.is_null() {
                event["webTerms"] = json!(true);
            } else if self.sign_in.terms_available {
                event["terms"] = json!(text);
            }
            event["minAge"] = json!(self.sign_in.minimum_age);
            event["showPopup"] = json!(terms["show_popup"] == true);
        }
        self.events.push(event);
    }

    pub(super) fn sign_in_command(&mut self, c: &V) {
        let value = s(&c["value"]);
        let cmd = s(&c["cmd"]);
        if self.closed
            || !self.foreground
            || self.sign_in.pending
            || (c["revision"].as_u64() != Some(self.sign_in.revision)
                && !(matches!(cmd, "auth" | "resend") && c.get("revision").is_none()))
        {
            return;
        }
        let mut request = match (cmd, self.auth.as_str()) {
            ("auth", "WaitPhoneNumber") => {
                json!({"@type":"setAuthenticationPhoneNumber","phone_number":value.trim()})
            }
            ("auth", "WaitCode") => json!({"@type":"checkAuthenticationCode","code":value.trim()}),
            ("auth", "WaitPassword") => {
                json!({"@type":"checkAuthenticationPassword","password":value})
            }
            ("auth", "WaitEmailAddress") => {
                json!({"@type":"setAuthenticationEmailAddress","email_address":value.trim()})
            }
            ("auth", "WaitEmailCode") => json!({"@type":"checkAuthenticationEmailCode",
                "code":{"@type":"emailAddressAuthenticationCode","code":value.trim()}}),
            ("resend", "WaitCode") => json!({"@type":"resendAuthenticationCode"}),
            ("qrLogin", "WaitPhoneNumber") => {
                let mut others = vec![];
                for id in array(&c["other"]).iter().map(n) {
                    if (1..(1_i64 << 53)).contains(&id) && !others.contains(&id) {
                        others.push(id);
                        if others.len() == 2 {
                            break;
                        }
                    }
                }
                json!({"@type":"requestQrCodeAuthentication","other_user_ids":others})
            }
            ("register", "WaitRegistration") => {
                let first = s(&c["first"]).trim();
                let last = s(&c["last"]).trim();
                if !self.sign_in.terms_available
                    || c["accepted"] != true
                    || (self.sign_in.minimum_age > 0 && c["ageConfirmed"] != true)
                    || !(1..=64).contains(&first.chars().count())
                    || last.chars().count() > 64
                {
                    self.error("Проверьте имя и подтвердите условия Telegram");
                    return;
                }
                json!({"@type":"registerUser","first_name":first,"last_name":last,
                    "disable_notification":c["silent"] != false})
            }
            // TDLib persists incomplete QR and registration states on close.
            // Read the live state before resetting, then drain any concurrent
            // authorization updates. TDLib has no atomic conditional logOut.
            ("cancelLogin", "WaitOtherDeviceConfirmation" | "WaitRegistration")
                if c["confirmed"] == true =>
            {
                json!({"@type":"getAuthorizationState"})
            }
            _ => return,
        };
        self.sign_in.pending = true;
        self.sign_in.request += 1;
        request["@extra"] = json!([
            "signIn",
            self.sign_in.revision,
            self.sign_in.request,
            if cmd == "cancelLogin" {
                "checkCancel"
            } else {
                cmd
            }
        ]);
        self.send(request);
    }

    pub(super) fn sign_in_result(&mut self, u: &V) {
        if !self.sign_in.pending
            || u["@extra"][1].as_u64() != Some(self.sign_in.revision)
            || u["@extra"][2].as_u64() != Some(self.sign_in.request)
        {
            return;
        }
        // On success the next authorization state completes this request.
        if u["@extra"][3] == "checkCancel" && ty(u) != "error" {
            if self.foreground
                && !self.closed
                && ty(u).strip_prefix("authorizationState") == Some(self.auth.as_str())
                && matches!(
                    self.auth.as_str(),
                    "WaitOtherDeviceConfirmation" | "WaitRegistration"
                )
            {
                self.sign_in.cancel_checked = true;
            } else {
                self.sign_in.pending = false;
            }
            return;
        }
        if u["@extra"][3] == "resend" {
            self.sign_in.pending = false;
        }
        if ty(u) == "error" {
            self.sign_in.pending = false;
            if matches!(s(&u["@extra"][3]), "auth" | "resend") {
                self.td_error(u, "login");
                return;
            }
            self.error(match s(&u["@extra"][3]) {
                _ if n(&u["code"]) == 429 => "Слишком много попыток. Попробуйте позже",
                "register" => "Не удалось создать аккаунт. Проверьте имя и подключение",
                "checkCancel" | "cancelLogin" => "Не удалось отменить вход. Повторите попытку",
                _ => "Не удалось получить QR-код. Проверьте подключение и повторите попытку",
            });
        }
    }
}
