use super::*;

// Only these values may cross the engine/UI boundary. Proxy objects and TDLib
// error messages can contain credentials and are kept in the TDLib requests.
#[derive(Default)]
pub(super) struct Diagnostics {
    serial: u64,
    token: Option<i64>,
    state: String,
    phase: &'static str,
    proxy: Option<bool>,
    proxy_type: &'static str,
    latency_ms: Option<u64>,
    reason: &'static str,
}

fn state_name(state: &str) -> &'static str {
    match state {
        "connectionStateWaitingForNetwork" => "connectionStateWaitingForNetwork",
        "connectionStateConnectingToProxy" => "connectionStateConnectingToProxy",
        "connectionStateConnecting" => "connectionStateConnecting",
        "connectionStateUpdating" => "connectionStateUpdating",
        "connectionStateReady" => "connectionStateReady",
        _ => "unknown",
    }
}

pub(super) fn error_reason(u: &V) -> &'static str {
    let message = s(&u["message"]).to_ascii_uppercase();
    let code = n(&u["code"]);
    if code == 408 || message.contains("TIMEOUT") || message.contains("TIMED OUT") {
        "timeout"
    } else if code == 429 {
        "rateLimit"
    } else if code == 401 || code == 403 {
        "denied"
    } else if message.contains("PROXY") || message.contains("SECRET") {
        "proxy"
    } else if message.contains("NETWORK")
        || message.contains("CONNECT")
        || message.contains("SOCKET")
    {
        "network"
    } else if code == 400 {
        "invalid"
    } else {
        "unavailable"
    }
}

pub(super) fn mtproto(c: &V) -> Option<V> {
    let host = s(&c["host"]).trim();
    let port = n(&c["port"]);
    let secret = s(&c["secret"]).trim();
    if host.is_empty() || !(1..=65535).contains(&port) || secret.is_empty() {
        return None;
    }
    Some(json!({"@type":"proxy","server":host,"port":port,
        "type":{"@type":"proxyTypeMtproto","secret":secret}}))
}

impl Engine {
    pub(super) fn diagnostics_invalidate(&mut self) {
        self.diagnostics.token = None;
        self.diagnostics.serial = self.diagnostics.serial.wrapping_add(1);
    }

    pub(super) fn diagnostics_close(&mut self, token: i64) {
        if self.diagnostics.token == Some(token) {
            self.diagnostics_invalidate();
        }
    }

    pub(super) fn diagnostics_start(&mut self, c: &V) {
        if !self.foreground || self.closed {
            return;
        }
        self.diagnostics_invalidate();
        self.diagnostics.token = Some(n(&c["token"]));
        self.diagnostics.phase = "loading";
        self.diagnostics.proxy = None;
        self.diagnostics.proxy_type = "";
        self.diagnostics.latency_ms = None;
        self.diagnostics.reason = "";
        if c["candidate"] == true {
            let Some(proxy) = mtproto(c) else {
                self.diagnostics.phase = "error";
                self.diagnostics.reason = "proxy";
                return self.diagnostics_emit();
            };
            self.diagnostics.phase = "testing";
            self.diagnostics.proxy = Some(true);
            self.diagnostics.proxy_type = "mtproto";
            self.diagnostics_emit();
            self.send(json!({"@type":"pingProxy","proxy":proxy,
                "@extra":["diagPing",self.diagnostics.serial]}));
            return;
        }
        self.diagnostics_emit();
        self.send(json!({"@type":"getProxies","@extra":["diagProxies",self.diagnostics.serial]}));
    }

    fn diagnostics_emit(&mut self) {
        let d = &self.diagnostics;
        if let Some(token) = d.token {
            self.events
                .push(json!({"event":"connectionDiagnostics","token":token,
                "state":state_name(&d.state),"phase":d.phase,"proxy":d.proxy,
                "proxyType":d.proxy_type,"latencyMs":d.latency_ms,"reason":d.reason}));
        }
    }

    pub(super) fn diagnostics_connection(&mut self, state: &str) {
        let state = state_name(state);
        if self.diagnostics.state != state {
            self.diagnostics.state = state.into();
            self.diagnostics_emit();
        }
    }

    pub(super) fn diagnostics_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        let tag = s(&extra[0]);
        if !matches!(tag, "diagProxies" | "diagPing") {
            return false;
        }
        if self.diagnostics.token.is_none()
            || extra[1].as_u64() != Some(self.diagnostics.serial)
            || !matches!(
                (tag, self.diagnostics.phase),
                ("diagProxies", "loading") | ("diagPing", "testing")
            )
        {
            return true;
        }
        if ty(u) == "error" {
            self.diagnostics.phase = "error";
            self.diagnostics.reason = error_reason(u);
            self.diagnostics_emit();
            return true;
        }
        if tag == "diagProxies" {
            let Some(proxies) = u["proxies"].as_array().filter(|_| ty(u) == "addedProxies") else {
                self.diagnostics.phase = "error";
                self.diagnostics.reason = "unavailable";
                self.diagnostics_emit();
                return true;
            };
            // An incomplete list cannot establish that the direct route is in use.
            let valid = proxies.iter().all(|p| {
                let proxy = &p["proxy"];
                ty(p) == "addedProxy"
                    && p["is_enabled"].is_boolean()
                    && ty(proxy) == "proxy"
                    && !s(&proxy["server"]).trim().is_empty()
                    && (1..=65535).contains(&n(&proxy["port"]))
                    && matches!(
                        ty(&proxy["type"]),
                        "proxyTypeMtproto" | "proxyTypeSocks5" | "proxyTypeHttp" | "proxyTypeWeb"
                    )
            });
            let mut enabled = proxies.iter().filter(|p| p["is_enabled"] == true);
            let active = enabled.next();
            if !valid || enabled.next().is_some() {
                self.diagnostics.phase = "error";
                self.diagnostics.reason = "unavailable";
                self.diagnostics_emit();
                return true;
            }
            let proxy = active.map(|p| &p["proxy"]);
            self.diagnostics.proxy = Some(proxy.is_some());
            self.diagnostics.proxy_type = match proxy.map(|p| ty(&p["type"])) {
                Some("proxyTypeMtproto") => "mtproto",
                Some("proxyTypeSocks5") => "socks5",
                Some("proxyTypeHttp") => "http",
                Some("proxyTypeWeb") => "web",
                Some(_) => "other",
                None => "",
            };
            if self.diagnostics.proxy_type == "web" {
                // Web proxies require a carrier WebView, which this client doesn't provide.
                self.diagnostics.phase = "error";
                self.diagnostics.reason = "unsupported";
                self.diagnostics_emit();
                return true;
            }
            self.diagnostics.phase = "testing";
            self.diagnostics_emit();
            // TDLib accepts null to measure the direct connection.
            self.send(json!({"@type":"pingProxy","proxy":proxy,
                "@extra":["diagPing",self.diagnostics.serial]}));
        } else {
            let seconds = u["seconds"]
                .as_f64()
                .filter(|v| v.is_finite() && *v >= 0.0 && *v <= 3600.0);
            if ty(u) == "seconds" && seconds.is_some() {
                self.diagnostics.phase = "done";
                self.diagnostics.latency_ms = seconds.map(|v| (v * 1000.0).round() as u64);
            } else {
                self.diagnostics.phase = "error";
                self.diagnostics.reason = "unavailable";
            }
            self.diagnostics_emit();
        }
        true
    }

    pub(super) fn diagnostics_proxy_error(&mut self, u: &V) {
        self.events
            .push(json!({"event":"proxyError","reason":error_reason(u)}));
    }
}
