package io.rustics.gram;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** Displays only the sanitized connection information returned by the engine. */
final class ConnectionDiagnostics {
    private static final AtomicLong SERIAL = new AtomicLong();
    private final MainActivity host;
    final SavedProxies saved;
    private AlertDialog dialog;
    private TextView message;
    private long token;
    private long windowSerial;
    private int slot, epoch;
    private boolean editing;

    ConnectionDiagnostics(MainActivity host) {
        this.host = host;
        saved = new SavedProxies(host);
    }

    private boolean begin(boolean editor) {
        close();
        if (host.client == null) return false;
        slot = host.client.slot();
        epoch = host.client.epoch();
        editing = editor;
        return currentScope();
    }

    void show() {
        if (!begin(false)) return;
        long window = ++windowSerial;
        Ui ui = host.ui;
        ScrollView scroll = new ScrollView(host);
        LinearLayout content = ui.col();
        content.setBackgroundColor(ui.surface);
        ui.pad(content, 20, 16);
        scroll.addView(content, Ui.FILL, Ui.WRAP);
        content.addView(ui.text("Диагностика подключения", 20, ui.ink, true), Ui.FILL, Ui.WRAP);
        ui.gap(content, 12);
        message = ui.text("Проверка подключения…", 16, ui.ink, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(message, Ui.FILL, Ui.WRAP);
        ui.gap(content, 12);
        content.addView(action("Настроить прокси", () -> {
            if (window != windowSerial) return;
            boolean valid = currentScope();
            close();
            if (valid) host.proxy();
        }), Ui.FILL, Ui.WRAP);
        content.addView(action("Проверить снова", () -> {
            if (window == windowSerial) refresh();
        }), Ui.FILL, Ui.WRAP);
        content.addView(action("Закрыть", () -> {
            if (window == windowSerial) close();
        }), Ui.FILL, Ui.WRAP);
        AlertDialog current = new AlertDialog.Builder(host).setView(scroll).create();
        dialog = current;
        current.setOnDismissListener(d -> {
            if (dialog == current) finish();
        });
        current.show();
        refresh();
    }

    void editProxy() {
        if (!begin(true)) return;
        long window = ++windowSerial;
        Ui ui = host.ui;
        ScrollView scroll = new ScrollView(host);
        LinearLayout form = ui.col();
        form.setBackgroundColor(ui.surface);
        ui.pad(form, 20, 16);
        scroll.addView(form, Ui.FILL, Ui.WRAP);
        form.addView(ui.text("Прокси MTProto", 20, ui.ink, true), Ui.FILL, Ui.WRAP);
        form.addView(action("Сохранённые прокси", () -> {
            if (window != windowSerial || !currentScope()) return;
            close();
            saved.show(null,null,null);
        }), Ui.FILL, Ui.WRAP);
        ui.gap(form, 12);
        EditText server = ui.field("Сервер", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 255);
        EditText port = ui.field("Порт", InputType.TYPE_CLASS_NUMBER, 5);
        EditText secret = ui.field("Секрет", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 512);
        MainActivity.Watch edited = new MainActivity.Watch() {
            @Override public void afterTextChanged(Editable ignored) {
                if (window != windowSerial || token == 0) return;
                if (currentScope()) host.cmd("connectionDiagnosticsClose", "token", token);
                token = 0;
                message.setText("");
            }
        };
        for (EditText field : new EditText[]{server, port, secret}) {
            field.addTextChangedListener(edited);
            form.addView(field, Ui.FILL, Ui.WRAP);
            ui.gap(form, 8);
        }
        message = ui.text("", 15, ui.muted, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(message, Ui.FILL, Ui.WRAP);
        form.addView(action("Проверить без включения", () -> {
            if (window != windowSerial || !currentScope()) return;
            token = SERIAL.incrementAndGet();
            message.setText("Проверка прокси…");
            host.cmd("connectionDiagnostics", "candidate", true, "token", token,
                    "host", server.getText().toString(), "port", port.getText().toString(),
                    "secret", secret.getText().toString());
        }), Ui.FILL, Ui.WRAP);
        form.addView(action("Сохранить без включения", () -> {
            if (window != windowSerial || !currentScope()) return;
            String address=server.getText().toString(), number=port.getText().toString(), key=secret.getText().toString();
            if(address.trim().isEmpty() || number.isEmpty() || key.trim().isEmpty()){
                message.setText("Укажите адрес, порт и секрет прокси");
                return;
            }
            close();
            saved.show(address,number,key);
        }), Ui.FILL, Ui.WRAP);
        form.addView(action("Включить", () -> {
            if (window != windowSerial || !currentScope()) return;
            host.cmd("proxy", "host", server.getText().toString(), "port", port.getText().toString(),
                    "secret", secret.getText().toString());
            close();
        }), Ui.FILL, Ui.WRAP);
        form.addView(action("Отключить", () -> {
            if (window != windowSerial || !currentScope()) return;
            host.cmd("noProxy");
            close();
        }), Ui.FILL, Ui.WRAP);
        form.addView(action("Отмена", () -> {
            if (window == windowSerial) close();
        }), Ui.FILL, Ui.WRAP);
        AlertDialog current = new AlertDialog.Builder(host).setView(scroll).create();
        dialog = current;
        if (current.getWindow() != null) current.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        current.setOnDismissListener(d -> {
            if (dialog == current) finish();
            secret.setText("");
        });
        current.show();
    }

    private Button action(String title, Runnable click) {
        Button button = host.ui.button(title, false, click);
        button.setSingleLine(false);
        button.setHorizontallyScrolling(false);
        button.setMaxLines(Integer.MAX_VALUE);
        button.setGravity(Gravity.CENTER);
        return button;
    }

    private boolean currentScope() {
        return host.connectionScope(slot, epoch);
    }

    private void refresh() {
        if (dialog == null) return;
        if (!currentScope()) { close(); return; }
        token = SERIAL.incrementAndGet();
        message.setText("Проверка подключения…");
        host.cmd("connectionDiagnostics", "token", token);
    }

    private void finish() {
        long previous = token;
        dialog = null;
        message = null;
        token = 0;
        windowSerial++;
        if (previous != 0 && currentScope()) host.cmd("connectionDiagnosticsClose", "token", previous);
    }

    void close() {
        saved.close();
        if (dialog == null) return;
        AlertDialog previous = dialog;
        finish();
        previous.dismiss();
    }

    void event(JSONObject event) {
        if (dialog == null || token == 0 || event.optLong("token") != token) return;
        if (!currentScope()) { close(); return; }
        String state;
        switch (event.optString("state")) {
            case "connectionStateWaitingForNetwork": state = "Ожидание сети. Проверьте подключение устройства."; break;
            case "connectionStateConnectingToProxy": state = "Устанавливается соединение с прокси."; break;
            case "connectionStateConnecting": state = "Устанавливается соединение с Telegram."; break;
            case "connectionStateUpdating": state = "Соединение установлено, данные обновляются."; break;
            case "connectionStateReady": state = "Соединение с Telegram работает."; break;
            default: state = "Состояние соединения пока неизвестно.";
        }
        String route = "Прокси пока не определён.";
        if (!event.isNull("proxy")) {
            if (!event.optBoolean("proxy")) route = "Прямое соединение, без прокси.";
            else {
                String type;
                switch (event.optString("proxyType")) {
                    case "mtproto": type = "MTProto"; break;
                    case "socks5": type = "SOCKS5"; break;
                    case "http": type = "HTTP"; break;
                    case "web": type = "Web"; break;
                    default: type = "другого типа";
                }
                route = "Включён прокси " + type + ".";
            }
        }
        String result;
        switch (event.optString("phase")) {
            case "testing": result = "Измеряется задержка…"; break;
            case "done": result = "Задержка до сервера Telegram · " + event.optLong("latencyMs") + " мс"; break;
            case "error": result = reason(event.optString("reason")); break;
            default: result = "Проверяется конфигурация…";
        }
        message.setText(editing ? result : "Состояние TDLib\n" + state + "\n\n" + route + "\n" + result);
    }

    static String reason(String reason) {
        switch (reason) {
            case "timeout": return "Сервер не ответил вовремя. Проверьте сеть и прокси.";
            case "rateLimit": return "Слишком много попыток. Попробуйте позже.";
            case "denied": return "Сервер отклонил запрос.";
            case "proxy": return "Проверьте параметры прокси.";
            case "network": return "Не удалось связаться с сервером. Проверьте сеть и прокси.";
            case "invalid": return "Telegram отклонил параметры запроса.";
            case "unsupported": return "Проверка веб-прокси недоступна в этой сборке.";
            default: return "Проверка подключения недоступна.";
        }
    }
}
