use super::*;

// Keep credentials in TDLib. The menu retains only what it can display.
#[derive(Default)]
pub(super) struct ProxyList {
    token: i64,
    revision: u64,
    pending: &'static str,
    id: i64,
    rows: Vec<V>,
}

fn proxy_row(added: &V) -> Option<V> {
    let proxy = &added["proxy"];
    let server = s(&proxy["server"]).trim();
    let port = n(&proxy["port"]);
    let id = n(&added["id"]);
    let kind = match ty(&proxy["type"]) {
        "proxyTypeMtproto" => "MTProto",
        "proxyTypeSocks5" => "SOCKS5",
        "proxyTypeHttp" => "HTTP",
        "proxyTypeWeb" => "Web",
        _ => return None,
    };
    if ty(added) != "addedProxy"
        || ty(proxy) != "proxy"
        || !added["is_enabled"].is_boolean()
        || !(1..=i32::MAX as i64).contains(&id)
        || !(1..=65535).contains(&port)
        || server.is_empty()
        || server.len() > 255
        || server
            .chars()
            .any(|c| c.is_control() || c.is_whitespace() || "/?#@".contains(c))
    {
        return None;
    }
    Some(json!({"id":id,"kind":kind,"server":server,"port":port,"active":added["is_enabled"]}))
}

impl Engine {
    pub(super) fn close_proxies(&mut self) {
        self.proxies.token = 0;
        self.proxies.rows.clear();
        self.proxies.pending = "";
        self.proxies.id = 0;
    }

    fn proxies_send(&mut self, step: &'static str, mut request: V) {
        self.proxies.revision += 1;
        self.proxies.pending = step;
        request["@extra"] = json!([
            "savedProxies",
            self.proxies.token,
            self.proxies.revision,
            step
        ]);
        self.send(request);
    }

    fn proxies_result(&mut self, reason: &str, ms: Option<u64>) {
        self.proxies.pending = "";
        self.events
            .push(json!({"event":"savedProxies","token":self.proxies.token,
            "revision":self.proxies.revision,"items":self.proxies.rows,
            "id":self.proxies.id,"reason":reason,"ms":ms}));
    }

    pub(super) fn proxies_command(&mut self, c: &V) {
        let token = n(&c["token"]);
        let action = s(&c["action"]);
        if token <= 0 {
            return;
        }
        if action == "close" && self.proxies.token == token {
            self.close_proxies();
            return;
        }
        if !self.foreground || self.closed {
            return;
        }
        if matches!(action, "list" | "save") {
            self.close_proxies();
            self.proxies.token = token;
            if action == "save" {
                if let Some(proxy) = diagnostics::mtproto(c) {
                    self.proxies_send("save",json!({"@type":"addProxy","proxy":proxy,"enable":false,"comment":"Rusticsgram"}));
                } else {
                    self.proxies_result("invalid", None);
                }
            } else {
                self.proxies_send("list", json!({"@type":"getProxies"}));
            }
            return;
        }
        if self.proxies.token != token
            || !self.proxies.pending.is_empty()
            || c["revision"].as_u64() != Some(self.proxies.revision)
        {
            return;
        }
        let id = n(&c["id"]);
        let Some(row) = self.proxies.rows.iter().find(|row| row["id"] == id) else {
            return;
        };
        self.proxies.id = id;
        let active = row["active"] == true;
        if row["kind"] == "Web" && matches!(action, "ping" | "enable") {
            self.proxies_result("unsupported", None);
            return;
        }
        let request = match action {
            "ping" => return self.proxies_send("lookup", json!({"@type":"getProxies"})),
            "enable" if !active => json!({"@type":"enableProxy","proxy_id":id}),
            "disable" if active => {
                return self.proxies_send("checkActive", json!({"@type":"getProxies"}))
            }
            "remove" if c["confirmed"] == true => json!({"@type":"removeProxy","proxy_id":id}),
            _ => return,
        };
        self.change_proxy(request);
    }

    fn change_proxy(&mut self, request: V) {
        self.diagnostics_invalidate();
        // Never allow another action from a snapshot preceding a mutation.
        self.proxies.rows.clear();
        self.proxies_send("change", request);
    }

    pub(super) fn proxies_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        let step = self.proxies.pending;
        if self.proxies.token <= 0
            || extra[1] != self.proxies.token
            || extra[2].as_u64() != Some(self.proxies.revision)
            || step.is_empty()
            || extra[3] != step
        {
            return;
        }
        if matches!(step, "list" | "lookup" | "checkActive") && ty(u) != "addedProxies" {
            self.proxies.rows.clear();
        }
        if ty(u) == "error" {
            self.proxies_result(diagnostics::error_reason(u), None);
            return;
        }
        let id = self.proxies.id;
        match (step, ty(u)) {
            ("change", "ok") | ("save", "addedProxy") => {
                self.proxies_send("list", json!({"@type":"getProxies"}));
            }
            ("list" | "lookup" | "checkActive", "addedProxies") => {
                let Some(entries) = u["proxies"].as_array() else {
                    self.proxies.rows.clear();
                    self.proxies_result("unavailable", None);
                    return;
                };
                let rows: Vec<_> = entries.iter().filter_map(proxy_row).collect();
                if rows.len() != entries.len()
                    || rows.iter().filter(|r| r["active"] == true).count() > 1
                {
                    self.proxies.rows.clear();
                    self.proxies_result("unavailable", None);
                    return;
                }
                if step == "checkActive" {
                    // disableProxy has no ID argument. Check the actual route
                    // again, even if the cached list said this row was active.
                    let before = self.proxies.rows.iter().find(|r| r["id"] == id);
                    let active = rows.iter().find(|r| r["active"] == true);
                    if before.is_some() && before == active {
                        self.change_proxy(json!({"@type":"disableProxy"}));
                        return;
                    }
                }
                if step == "lookup" {
                    let before = self.proxies.rows.iter().find(|row| row["id"] == id);
                    let selected = entries.iter().find(|entry| n(&entry["id"]) == id);
                    if let (Some(row), Some(entry)) = (before, selected) {
                        if proxy_row(entry).as_ref() == Some(row) {
                            self.proxies_send(
                                "ping",
                                json!({"@type":"pingProxy","proxy":entry["proxy"]}),
                            );
                            return;
                        }
                    }
                }
                self.proxies.rows = rows;
                self.proxies_result(if step == "list" { "" } else { "unavailable" }, None);
            }
            ("ping", "seconds") => {
                let ms = u["seconds"]
                    .as_f64()
                    .filter(|v| v.is_finite() && (0.0..=3600.0).contains(v))
                    .map(|v| (v * 1000.0).round() as u64);
                self.proxies_result(if ms.is_some() { "" } else { "unavailable" }, ms);
            }
            _ => self.proxies_result("unavailable", None),
        }
    }
}
