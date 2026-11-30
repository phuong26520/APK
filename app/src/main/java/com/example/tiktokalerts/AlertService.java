package com.example.tiktokalerts;

import android.app.*;
import android.content.*;
import android.content.SharedPreferences;
import android.os.*;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.speech.tts.TextToSpeech;
import android.media.MediaPlayer;
import android.media.AudioAttributes;
import android.media.SoundPool;
import java.io.File;
import java.io.InputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URL;
import androidx.annotation.Nullable;
import okhttp3.*;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;

public class AlertService extends Service {
    public static final String OVERLAY_EVENT = "com.example.tiktokalerts.OVERLAY_EVENT";
    public static final String OVERLAY_START_EDIT = "com.example.tiktokalerts.OVERLAY_START_EDIT";
    public static final String OVERLAY_END_EDIT = "com.example.tiktokalerts.OVERLAY_END_EDIT";
    public static final String OVERLAY_REFRESH = "com.example.tiktokalerts.OVERLAY_REFRESH";
    public static final String OVERLAY_UPDATE_TEXT_SIZE = "com.example.tiktokalerts.OVERLAY_UPDATE_TEXT_SIZE";
    private static final int REMINDER_AUDIO_VERSION = 6;
    public static final String START = "START";
    private static final int NOTIFICATION_ID = 42;
    private final OkHttpClient http = new OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build();
    private final ExecutorService preloadExecutor = Executors.newSingleThreadExecutor();
    private boolean reminderDue;
    private static final class Clip {
        final String url, kind; final int priority;
        Clip(String url, int priority, String kind) { this.kind = kind; this.url = url; this.priority = priority; }
    }
    private final LinkedList<Clip> audioQueue = new LinkedList<>();
    private SoundPool soundPool;
    private int giftCoinSound;
    private int giftKissSound;
    private TextToSpeech tts;
    private WebSocket socket;
    private boolean speaking;
    private boolean audioLoading;
    private boolean stopping;
    private MediaPlayer audioPlayer;
    private long startedAt;
    private final Runnable reconnectTask = () -> { if (!stopping) connect(); };
    private final Random random = new Random();
    private int reminderIndex;
    private String lastCommandId = "";
    private final Runnable shareReminder = new Runnable() {
        @Override public void run() {
            if (stopping) return;
            reminderDue = true;
            playNextAudio();
            scheduleShareReminder();
        }
    };
    private final Handler handler = new Handler(Looper.getMainLooper());
    private static final class OverlayItem { final String kind, message; OverlayItem(String kind, String message) { this.kind = kind; this.message = message; } }
    private final ArrayDeque<OverlayItem> overlayQueue = new ArrayDeque<>();
    private final ArrayList<TextView> overlayViews = new ArrayList<>();
    private final ArrayList<WindowManager.LayoutParams> overlayParams = new ArrayList<>();
    private final ArrayList<Integer> overlaySlots = new ArrayList<>();
    private final Map<View, Runnable> overlayTimeouts = new HashMap<>();
    private final Map<View, String> overlayIds = new HashMap<>();
    private boolean overlayEditing;
    private void overlayLog(String value) { addEvent("OVERLAY_" + value); }
    private boolean overlayKindEnabled(String kind, SharedPreferences p) { return p.getBoolean("overlay_kind_" + kind, !"member".equals(kind) && !"social_join".equals(kind)); }
    private void updateOverlayTextSize(int size) { size = Math.max(12, Math.min(36, size)); getSharedPreferences("main", MODE_PRIVATE).edit().putInt("overlay_text_size", size).apply(); WindowManager wm = (WindowManager)getSystemService(WINDOW_SERVICE); for (int i = 0; i < overlayViews.size(); i++) { TextView view = overlayViews.get(i); view.setTextSize(size); view.requestLayout(); try { wm.updateViewLayout(view, overlayParams.get(i)); } catch (Exception ignored) {} Runnable timeout = overlayTimeouts.get(view); if (!overlayEditing && timeout != null) { handler.removeCallbacks(timeout); handler.postDelayed(timeout, 3500); } } }
    private void filterOverlayQueue(SharedPreferences p) { overlayQueue.removeIf(item -> !overlayKindEnabled(item.kind, p)); }
    private void enqueueOverlay(String kind, String message) {
        SharedPreferences p = getSharedPreferences("main", MODE_PRIVATE); filterOverlayQueue(p); if (!p.getBoolean("overlay_enabled", true)) { overlayLog("TEST_REJECTED_DISABLED"); return; } if (!overlayKindEnabled(kind, p)) { overlayLog("TEST_REJECTED_KIND_" + kind); return; }
        if ("test".equals(kind)) { overlayQueue.removeIf(item -> "test".equals(item.kind)); for (int i = overlayViews.size() - 1; i >= 0; i--) if ("test".equals(overlayIds.get(overlayViews.get(i)))) removeOverlayAt(i, "TEST_REPLACED"); }
        if (overlayQueue.size() >= 9) overlayQueue.removeFirst(); overlayQueue.addLast(new OverlayItem(kind, message)); overlayLog("QUEUE_ADD"); showOverlayQueue();
    }
    private void removeOverlayAt(int index, String reason) { View view = overlayViews.get(index); Runnable timeout = overlayTimeouts.remove(view); if (timeout != null) handler.removeCallbacks(timeout); try { ((WindowManager)getSystemService(WINDOW_SERVICE)).removeView(view); } catch (Exception ignored) {} overlayViews.remove(index); overlayParams.remove(index); overlaySlots.remove(index); overlayIds.remove(view); overlayLog("HIDE reason=" + reason); }
    private int nextOverlaySlot() { for (int slot = 0; slot < 9; slot++) if (!overlaySlots.contains(slot)) return slot; return 0; }
    private void seedOrientationPositions(SharedPreferences p, String orientation) { String other = "landscape".equals(orientation) ? "portrait" : "landscape"; SharedPreferences.Editor e = p.edit(); for (int slot = 0; slot < 9; slot++) { String target = "overlay_" + orientation + "_position_" + slot; if (!p.contains(target + "_x")) { int oldX = p.getInt("overlay_" + other + "_position_" + slot + "_x", p.getInt("overlay_position_" + slot + "_x", 20)); int oldY = p.getInt("overlay_" + other + "_position_" + slot + "_y", p.getInt("overlay_position_" + slot + "_y", 100 + slot * 90)); e.putInt(target + "_x", oldX).putInt(target + "_y", oldY); } } e.apply(); }
    private void showOverlayQueue() {
        if (!Settings.canDrawOverlays(this)) return;
        SharedPreferences p = getSharedPreferences("main", MODE_PRIVATE); int count = Math.max(1, Math.min(9, p.getInt("overlay_count", 1))); String orientation = p.getString("overlay_orientation", "portrait"); seedOrientationPositions(p, orientation); filterOverlayQueue(p);
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        while (overlayViews.size() > count) { int last = overlayViews.size() - 1; View removed = overlayViews.remove(last); Runnable oldTimeout = overlayTimeouts.remove(removed); if (oldTimeout != null) handler.removeCallbacks(oldTimeout); try { wm.removeView(removed); } catch (Exception ignored) {} overlayParams.remove(last); overlaySlots.remove(last); /* Keep the slot coordinates in SharedPreferences for later count increases. */ }
        while (overlayViews.size() < count && !overlayQueue.isEmpty()) {
            OverlayItem item = overlayQueue.removeFirst();
            TextView view = new TextView(this); view.setTextColor(Color.rgb(50, 205, 50)); view.setTextSize(p.getInt("overlay_text_size", 18)); view.setGravity(Gravity.CENTER); view.setPadding(2, 0, 2, 0); view.setBackgroundColor(Color.TRANSPARENT); view.setShadowLayer(5, 2, 2, Color.BLACK);
            int slot = nextOverlaySlot(); WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-2, -2, Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE, overlayEditing ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE : WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, android.graphics.PixelFormat.TRANSLUCENT); lp.gravity = Gravity.TOP | Gravity.START; String currentOrientation = p.getString("overlay_orientation", "portrait"); String positionPrefix = "overlay_" + currentOrientation + "_position_"; lp.x = p.getInt(positionPrefix + slot + "_x", 20); lp.y = p.getInt(positionPrefix + slot + "_y", 100 + slot * 90); final int stableSlot = slot; final float[] lastTouch = new float[2]; view.setOnTouchListener((v, e) -> { if (!overlayEditing) return false; if (e.getAction() == MotionEvent.ACTION_DOWN) { lastTouch[0] = e.getRawX(); lastTouch[1] = e.getRawY(); return true; } if (e.getAction() == MotionEvent.ACTION_MOVE || e.getAction() == MotionEvent.ACTION_UP) { lp.x += (int)(e.getRawX() - lastTouch[0]); lp.y += (int)(e.getRawY() - lastTouch[1]); lastTouch[0] = e.getRawX(); lastTouch[1] = e.getRawY(); clampOverlayPosition(lp, view); wm.updateViewLayout(view, lp); if (e.getAction() == MotionEvent.ACTION_UP) { String savePrefix = "overlay_" + p.getString("overlay_orientation", "portrait") + "_position_"; p.edit().putInt(savePrefix + stableSlot + "_x", lp.x).putInt(savePrefix + stableSlot + "_y", lp.y).apply(); overlayLog("POSITION_CHANGED"); } return true; } return true; });
            view.setText(item.message); wm.addView(view, lp); overlayViews.add(view); overlayParams.add(lp); overlaySlots.add(stableSlot); overlayLog("SHOW"); Runnable timeout = () -> { if (overlayEditing) return; try { wm.removeView(view); } catch (Exception ignored) {} int at = overlayViews.indexOf(view); if (at >= 0) { overlayViews.remove(at); overlayParams.remove(at); overlaySlots.remove(at); } overlayTimeouts.remove(view); overlayLog("HIDE"); showOverlayQueue(); }; overlayTimeouts.put(view, timeout); if (!overlayEditing) handler.postDelayed(timeout, 3500);
        }
    }
    private void updateOverlayTouchFlags() { WindowManager wm = (WindowManager)getSystemService(WINDOW_SERVICE); for (int i = 0; i < overlayViews.size(); i++) { WindowManager.LayoutParams lp = overlayParams.get(i); lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | (overlayEditing ? 0 : WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE); try { wm.updateViewLayout(overlayViews.get(i), lp); } catch (Exception ignored) {} Runnable timeout = overlayTimeouts.get(overlayViews.get(i)); if (overlayEditing && timeout != null) handler.removeCallbacks(timeout); else if (!overlayEditing && timeout != null) handler.postDelayed(timeout, 3500); } }
    private void clampExistingOverlays() { WindowManager wm = (WindowManager)getSystemService(WINDOW_SERVICE); for (int i = 0; i < overlayViews.size(); i++) { WindowManager.LayoutParams lp = overlayParams.get(i); clampOverlayPosition(lp, overlayViews.get(i)); try { wm.updateViewLayout(overlayViews.get(i), lp); } catch (Exception ignored) {} } }
    private void clampOverlayPosition(WindowManager.LayoutParams lp, View view) { android.util.DisplayMetrics dm = getResources().getDisplayMetrics(); lp.x = Math.max(0, Math.min(Math.max(0, dm.widthPixels - view.getWidth()), lp.x)); lp.y = Math.max(0, Math.min(Math.max(0, dm.heightPixels - view.getHeight()), lp.y)); }
    private void removeAllOverlays() { WindowManager wm = (WindowManager)getSystemService(WINDOW_SERVICE); for (TextView view : new ArrayList<>(overlayViews)) try { wm.removeView(view); } catch (Exception ignored) {} overlayViews.clear(); overlayParams.clear(); }
    private String timeGreeting() {
        Calendar now = Calendar.getInstance();
        int hour = now.get(Calendar.HOUR_OF_DAY);
        String period = hour < 11 ? "buổi sáng" : hour < 14 ? "buổi trưa" : hour < 18 ? "buổi chiều" : "buổi tối";
        String host = getSharedPreferences("main", MODE_PRIVATE).getString("host_name", "").trim();
        String spokenHost = host.isEmpty() ? "" : speechName(host);
        return spokenHost.isEmpty()
                ? "Cảm ơn các bạn đã tham gia phiên live. Chúc các bạn " + period + " vui vẻ nha."
                : "Cảm ơn các bạn đã tham gia phiên live của " + spokenHost + ". Chúc các bạn " + period + " vui vẻ nha.";
    }
    private void scheduleShareReminder() {
        if (!stopping) {
            long delay = 45000L;
            handler.removeCallbacks(shareReminder);
            handler.postDelayed(shareReminder, delay);
        }
    }
    private final Runnable uptime = new Runnable() {
        @Override public void run() {
            if (startedAt > 0) {
                long seconds = (System.currentTimeMillis() - startedAt) / 1000;
                update(String.format(Locale.US, "Đang chạy • %02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60));
                handler.postDelayed(this, 1000);
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate(); stopping = false; createChannel(); startedAt = System.currentTimeMillis();
        getSharedPreferences("main", MODE_PRIVATE).edit().putBoolean("running", true).apply();
        String preferredEngine = "com.google.android.tts";
        try { if (getPackageManager().getApplicationInfo(preferredEngine, 0) != null) { tts = new TextToSpeech(this, this::initVietnameseVoice, preferredEngine); } } catch (Exception ignored) { }
        if (tts == null) { tts = new TextToSpeech(this, this::initVietnameseVoice); setStatus("TTS: không tìm thấy Google Speech Services, đang dùng engine mặc định"); }
        startForeground(NOTIFICATION_ID, notification("Đang kết nối LIVE")); initSoundEffects(); handler.post(uptime); preloadQuickAudio(); scheduleShareReminder(); connect();
    }
    private void initVietnameseVoice(int status) {
        if (status != TextToSpeech.SUCCESS) { setStatus("TTS lỗi khởi tạo: " + status); return; }
        Locale vietnamese = Locale.forLanguageTag("vi-VN");
        int languageStatus = tts.setLanguage(vietnamese);
        try { for (android.speech.tts.Voice candidate : tts.getVoices()) { Locale locale = candidate.getLocale(); if ("vi".equalsIgnoreCase(locale.getLanguage()) && "VN".equalsIgnoreCase(locale.getCountry()) && !candidate.isNetworkConnectionRequired()) { tts.setVoice(candidate); break; } } } catch (Exception ignored) { }
        applyVoiceStyle();
        String engine = tts.getDefaultEngine();
        String voice = tts.getVoice() == null ? "unknown" : tts.getVoice().getName();
        setStatus("TTS engine: " + engine + " | voice: " + voice + " | lang: vi-VN");
        if (languageStatus == TextToSpeech.LANG_MISSING_DATA || languageStatus == TextToSpeech.LANG_NOT_SUPPORTED) setStatus("TTS: engine chưa có dữ liệu tiếng Việt");
    }
    private void preloadQuickAudio() {
        SharedPreferences cachePrefs = getSharedPreferences("main", MODE_PRIVATE); long lastCheck = cachePrefs.getLong("audio_manifest_checked_at", 0); if (System.currentTimeMillis() - lastCheck < 6 * 60 * 60 * 1000L) return;
        preloadExecutor.execute(() -> { for (int attempt = 0; attempt < 2 && !stopping; attempt++) { try {
                JSONObject root = new JSONObject(new String(new URL("https://henkeo.net/live/audio-manifest").openStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                org.json.JSONArray items = root.optJSONArray("items"); if (items == null) throw new IOException("Manifest items missing");
                File dir = new File(getCacheDir(), "live-audio"); dir.mkdirs();
                for (int i = 0; i < items.length(); i++) { JSONObject item = items.getJSONObject(i); String filename = item.getString("filename"); File target = new File(dir, filename); if (target.length() == 0) downloadClip(item.getString("audio_url"), target); }
                cachePrefs.edit().putLong("audio_manifest_checked_at", System.currentTimeMillis()).apply(); return;
            } catch (Exception error) { if (attempt == 1) setStatus("AUDIO CACHE: chưa tải được câu nhanh - " + error.getMessage()); else try { Thread.sleep(1500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); return; } } } });
    }
    private void connect() {
        if (stopping) return;
        SharedPreferences p = getSharedPreferences("main", MODE_PRIVATE);
        // MainActivity uses activity preferences; copy values through the service-compatible default prefs below.
        String endpoint = "wss://henkeo.net/live/ws";
        String accountId = p.getString("account", "");
        if (accountId.isBlank()) { setStatus("LỖI CONFIG: username TikTok đang trống"); stopSelf(); return; }
        setStatus("Đang kết nối relay cố định | TikTok: @" + accountId);
        Request req = new Request.Builder().url(endpoint).build();
        socket = http.newWebSocket(req, new WebSocketListener() {
            @Override public void onOpen(WebSocket ws, Response r) { sendAuth(ws, p); }
            @Override public void onMessage(WebSocket ws, String text) { handle(text); }
            @Override public void onFailure(WebSocket ws, Throwable e, Response r) { if (stopping) return; String code = r == null ? "no-http-response" : String.valueOf(r.code()); String detail = e.getClass().getSimpleName() + ": " + (e.getMessage() == null ? "unknown error" : e.getMessage()); setStatus("LỖI KẾT NỐI [HTTP " + code + "]: " + detail); handler.removeCallbacks(reconnectTask); handler.postDelayed(reconnectTask, 5000); }
            @Override public void onClosed(WebSocket ws, int code, String reason) { if (!stopping) { setStatus("Mất kết nối [code " + code + "]: " + reason + " • tự kết nối lại"); handler.removeCallbacks(reconnectTask); handler.postDelayed(reconnectTask, 5000); } }
        });
    }
    private void sendAuth(WebSocket ws, android.content.SharedPreferences p) { try { setStatus("Đã kết nối relay • đang theo dõi TikTok"); JSONObject j = new JSONObject().put("type", "auth").put("role", "monitor").put("subscribe_username", p.getString("account", "phzg999")); ws.send(j.toString()); } catch (Exception error) { setStatus("LỖI AUTH: " + error.getClass().getSimpleName() + " - " + error.getMessage()); } }
    private String reminderCommandText(int command) {
        SharedPreferences preferences = getSharedPreferences("main", MODE_PRIVATE);
        String host = preferences.getString("host_name", "").trim();
        String spokenHost = host.isEmpty() ? "" : speechName(host);
        Calendar now = Calendar.getInstance();
        int hour = now.get(Calendar.HOUR_OF_DAY);
        String period = hour < 11 ? "buổi sáng" : hour < 14 ? "buổi trưa" : hour < 18 ? "buổi chiều" : "buổi tối";
        if (command == 1) return spokenHost.isEmpty() ? "Hãy follow và thả tim giúp nha." : "Hãy follow và thả tim giúp " + spokenHost + " nha.";
        if (command == 2) return spokenHost.isEmpty() ? "Cảm ơn các bạn đã tham gia phiên live. Chúc các bạn " + period + " vui vẻ nha." : "Cảm ơn các bạn đã tham gia phiên live của " + spokenHost + ". Chúc các bạn " + period + " vui vẻ nha.";
        if (command == 3) return "Anh em qua follow kênh a cộng pê hắc dét gờ chín chín chín giúp với nha.";
        if (command == 4 && "doramineeeee".equalsIgnoreCase(preferences.getString("account", "").trim())) return "Dorami live nhiều game ngẫu nhiên theo tâm trạng nhé.";
        return "";
    }
    private void handle(String text) {
        try { JSONObject root = new JSONObject(text); String type = root.optString("type");
            if ("ready".equals(type)) { setStatus("Đã kết nối monitor • đang nhận trạng thái LIVE"); return; }
            if ("quick_action".equals(type)) { JSONObject data = root.optJSONObject("data"); if (data != null) { String quick = data.optString("tts_text", data.optString("message", "")); if (!quick.isBlank()) { String quickAudio = data.optString("audio_url", "").trim(); addEvent("QUICK: " + quick + (quickAudio.isBlank() ? "" : " | AUDIO VPS")); if (!quickAudio.isBlank()) playAudio(quickAudio, "quick", 200); else { setStatus("AUDIO ERROR: server chưa trả audio_url cho quick action"); } } } return; }
            if ("event".equals(type)) { JSONObject data = root.optJSONObject("data"); if (data != null && "command_debug".equals(data.optString("event"))) { addEvent("COMMAND DEBUG: " + data.optString("message", "")); return; } if (data != null && "command".equals(data.optString("event"))) { String commandId = data.optString("command_id", ""); if (!commandId.isBlank() && commandId.equals(lastCommandId)) return; if (!commandId.isBlank()) lastCommandId = commandId; String command = data.optString("command", ""); if (command.matches("/[1-4]")) { String commandAudio = data.optString("audio_url", "").trim(); addEvent("COMMAND: " + command + " | audio=" + (!commandAudio.isBlank())); if (!commandAudio.isBlank()) { playAudio(commandAudio, "command", 180); } else { String commandText = reminderCommandText(Integer.parseInt(command.substring(1))); if (!commandText.isBlank()) { String encoded = android.net.Uri.encode(commandText); playAudio("https://henkeo.net/live/audio-text?v=" + REMINDER_AUDIO_VERSION + "&text=" + encoded, "command", 180); } } } return; } }

            if ("error".equals(type)) { setStatus("Lỗi monitor: " + root.optString("message", "server từ chối kết nối")); return; }
            if ("live_state".equals(type)) { JSONObject data = root.optJSONObject("data"); if (data != null) { String state = data.optString("state", "Chưa xác định"); if ("blocked".equals(state)) state = "Bị TikTok chặn thiết bị"; int viewerValue = data.optInt("viewer_count", -1); String viewers = viewerValue > 0 ? String.valueOf(viewerValue) : "--"; getSharedPreferences("main", MODE_PRIVATE).edit().putString("live_state", state).putString("viewer_count", viewers).apply(); addEvent("LIVE: " + state + " | Người xem: " + viewers); } return; }
            if (!"event".equals(type)) return; JSONObject event = root.getJSONObject("data"); String id = event.optString("event_id"); String kind = event.optString("event", "event").toLowerCase(Locale.ROOT); String name = cleanDisplayName(event.optString("display_name", ""));
            String message = event.optString("message", "Có thông báo mới");
            String speech;
            if ("gift".equals(kind)) {
                String giftName = event.optString("gift_name", "một món quà").trim(); if (giftName.isEmpty()) giftName = "một món quà";
                int count = event.optInt("gift_count", 1); if (count <= 0) count = 1;
                message = name + " đã tặng " + count + " " + giftName;
                speech = "Cảm ơn " + name + " đã tặng " + count + " " + giftName;
            } else if ("chat".equals(kind)) {
                String comment = event.optString("comment", "").trim();
                String readable = readableTextEmotes(comment); String[] iconMatches = readable.split("icon "); String plain = readable.replaceAll("icon (cười lớn|cười|buồn|vui|yêu thích|khóc|tức giận)", "").replaceAll("[\\s\\u200B\\u200C\\u200D\\uFE0F]+", " ").trim(); StringBuilder icons = new StringBuilder(); for (String part : iconMatches) { if (part.matches("(cười lớn|cười|buồn|vui|yêu thích|khóc|tức giận).*")) { if (icons.length() > 0) icons.append(" và "); icons.append("icon ").append(part.replaceAll("\\s.*", "").trim()); } } String iconText = icons.length() > 0 ? " đã thả " + icons.toString().replace("icon yêu thích", "tim") : "";
                if (plain.isEmpty() && iconText.length() > 0) { message = name + iconText; speech = name + iconText; } else if (!plain.isEmpty() && iconText.length() > 0) { message = name + " đã nói " + plain + " và" + iconText; speech = message; } else { message = comment.isEmpty() ? name + " đã gửi một tin nhắn" : name + ": " + plain; speech = comment.isEmpty() ? name + " đã gửi một tin nhắn" : name + " nói " + plain; }
            } else {
                speech = event.optString("tts_text", message);
            }
            if ("like".equals(kind)) { message = name + " đã thả tim"; speech = name + " đã thả tim"; }
            if ("gift".equals(kind)) { getSharedPreferences("main", MODE_PRIVATE).edit().putString("gift_name", event.optString("gift_name", "một món quà")).putString("gift_icon_url", event.optString("gift_icon_url", "")).apply(); }
            addEvent(kind.toUpperCase(Locale.ROOT) + ": " + message);
            if ("gift".equals(kind) || "like".equals(kind) || "follow".equals(kind) || "share".equals(kind) || "chat".equals(kind) || "member".equals(kind) || "social_join".equals(kind)) { String overlayKind = kind; String overlayMessage = message; handler.post(() -> { try { overlayLog("EVENT_UI kind=" + overlayKind); enqueueOverlay(overlayKind, overlayMessage); } catch (RuntimeException uiError) { overlayLog("EVENT_UI_ERROR kind=" + overlayKind + " error=" + uiError.getClass().getSimpleName()); } }); }
            String audioUrl = event.optString("audio_url", "").trim();
            if (!audioUrl.isBlank()) { addEvent("AUDIO: đang phát giọng VPS"); playAudio(audioUrl, kind, event.optInt("priority", "gift".equals(kind) ? 200 : ("member".equals(kind) || "social_join".equals(kind) ? 80 : ("like".equals(kind) ? 0 : 10)))); }
            else if (!("chat".equals(kind) && message.contains("tin nhắn bị ẩn"))) { addEvent("AUDIO ERROR: missing audio_url from VPS"); setStatus("AUDIO ERROR: server did not send audio_url for event"); }
            else { addEvent("AUDIO: đã bỏ qua tin nhắn bị lọc"); }
            if (socket != null) socket.send(new JSONObject().put("type", "ack").put("event_id", id).toString());
        } catch (Exception error) { setStatus("LỖI EVENT: " + error.getClass().getSimpleName() + " - " + error.getMessage()); }
    }
    private String readableTextEmotes(String text) {
        return text.replaceAll("(?i)(:-?D|=+D|x-?D|XD|:D+)", " icon cười lớn ")
                .replaceAll("(=+\\)|:+\\)+|:-?\\)+)", " icon cười ")
                .replaceAll("(=+\\(|:+\\(+|:-?\\(+)", " icon buồn ")
                .replaceAll("(?i)(;-?\\)|;D|\\^[_-]?\\^|\\^\\^)", " icon vui ")
                .replaceAll("(<3|♥|❤)", " icon yêu thích ")
                .replaceAll("(?i)(T_T|T-T|:'\\(|:\\'\\()", " icon khóc ")
                .replaceAll("(>:|>:-\\(|>:\\()", " icon tức giận ");
    }
    private String cleanDisplayName(String raw) {
        String name = raw == null ? "" : raw.trim().replaceFirst("[0-9]+\\s*$", "").trim();
        name = name.replaceAll("[^\\p{L}\\s.'-]", "").trim();
        return name.length() >= 2 ? name : "một người xem";
    }
    private void addEvent(String text) { SharedPreferences p = getSharedPreferences("main", MODE_PRIVATE); String old = p.getString("events", ""); String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date()) + "  " + text; String result = (old + "\n" + line).trim(); String[] lines = result.split("\\n"); if (lines.length > 100) result = String.join("\n", Arrays.copyOfRange(lines, lines.length - 100, lines.length)); p.edit().putString("events", result).apply(); }
    private void initSoundEffects() {
        SoundPool.Builder builder = new SoundPool.Builder().setMaxStreams(3);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) builder.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        soundPool = builder.build();
        soundPool.setOnLoadCompleteListener((pool, sampleId, status) -> { if (status != 0) setStatus("SFX ERROR: không tải được effect " + sampleId); });
        giftCoinSound = soundPool.load(this, R.raw.gift_coin, 1);
        giftKissSound = soundPool.load(this, R.raw.gift_kiss, 1);
    }
    // Owned by the main looper, separate from speech playback.
    private final LinkedList<MediaPlayer> effects = new LinkedList<>();
    private void releaseEffect(MediaPlayer player) {
        if (effects.remove(player)) player.release();
    }
    private void playEffect(int resourceId) {
        if (stopping) return;
        MediaPlayer player = null;
        try {
            if (effects.size() >= 3) releaseEffect(effects.getFirst());
            player = MediaPlayer.create(this, resourceId);
            if (player == null) { setStatus("SFX ERROR: MediaPlayer.create trả null"); return; }
            effects.add(player);
            SharedPreferences volumePrefs = getSharedPreferences("main", MODE_PRIVATE);
            float effectVolume = Math.max(0f, Math.min(1f, volumePrefs.getInt("effect_volume", 90) / 100f));
            player.setVolume(effectVolume, effectVolume);
            player.setOnCompletionListener(this::releaseEffect);
            player.setOnErrorListener((failed, what, extra) -> { setStatus("SFX ERROR: " + what + "/" + extra); releaseEffect(failed); return true; });
            player.start();
        } catch (RuntimeException error) {
            if (player != null) releaseEffect(player);
            setStatus("SFX ERROR: " + error.getMessage());
        }
    }

    private void playJoinEffect() {
        playEffect(R.raw.viewer_join);
    }

    private void playGiftEffectAtVoiceStart() {
        int sound = random.nextBoolean() ? giftCoinSound : giftKissSound;
        float volume = Math.max(0f, Math.min(1f, getSharedPreferences("main", MODE_PRIVATE).getInt("effect_volume", 90) / 100f));
        if (soundPool != null && sound != 0 && soundPool.play(sound, volume, volume, 1, 0, 1f) != 0) {
            addEvent("SFX: gift effect bắt đầu cùng voice");
            return;
        }
        try {
            MediaPlayer fallback = MediaPlayer.create(this, random.nextBoolean() ? R.raw.gift_coin : R.raw.gift_kiss);
            if (fallback == null) { setStatus("SFX ERROR: effect gift chưa load"); return; }
            fallback.setVolume(volume, volume);
            fallback.setOnCompletionListener(MediaPlayer::release);
            fallback.setOnErrorListener((player, what, extra) -> { player.release(); setStatus("SFX ERROR: " + what + "/" + extra); return true; });
            fallback.start();
            addEvent("SFX: gift fallback bắt đầu cùng voice");
        } catch (RuntimeException error) { setStatus("SFX ERROR: " + error.getMessage()); }
    }

    private void playAudio(String url, String kind, int priority) {
        handler.post(() -> {
            if (stopping) return;
            int i = 0;
            while (i < audioQueue.size() && audioQueue.get(i).priority >= priority) i++;
            audioQueue.add(i, new Clip(url, priority, "social_join".equals(kind) ? "member" : kind));
            if (audioQueue.size() > 30) {
                // Keep a busy category from exhausting slots for the other two.
                Clip victim = audioQueue.getLast();
                for (String lane : new String[]{"member", "chat", "gift"}) {
                    int count = 0; Clip lowest = null;
                    for (Clip clip : audioQueue) if (lane.equals(clip.kind)) { count++; lowest = clip; }
                    if (count > 10 && (victim.priority > lowest.priority || victim == audioQueue.getLast())) { victim = lowest; break; }
                }
                if ("gift".equals(victim.kind)) {
                    for (Iterator<Clip> it = audioQueue.descendingIterator(); it.hasNext();) {
                        Clip candidate = it.next();
                        if (!"gift".equals(candidate.kind)) { victim = candidate; break; }
                    }
                }
                audioQueue.remove(victim);
            }
            playNextAudio();
        });
    }
    private final String[] rotation = {"member", "member", "chat", "chat", "follow", "share", "like"};
    private int nextSlot;
    private int consecutiveGifts;
    private Clip pollAudio() {
        boolean hasOther = false;
        for (Clip queued : audioQueue) if (!"gift".equals(queued.kind)) { hasOther = true; break; }
        if (consecutiveGifts < 2 || !hasOther) for (Iterator<Clip> it = audioQueue.iterator(); it.hasNext();) {
            Clip clip = it.next();
            if ("gift".equals(clip.kind)) { it.remove(); consecutiveGifts++; return clip; }
        }
        if (reminderDue) {
            reminderDue = false;
            SharedPreferences preferences = getSharedPreferences("main", MODE_PRIVATE);
            String host = preferences.getString("host_name", "").trim();
            String account = preferences.getString("account", "").trim();
            String spokenHost = host.isEmpty() ? "" : speechName(host);
            boolean doramiAccount = "doramineeeee".equalsIgnoreCase(account);
            int cycleLength = doramiAccount ? 4 : 3;
            int reminderType = reminderIndex % cycleLength;
            String text;
            if (reminderType == 0) {
                text = spokenHost.isEmpty()
                        ? "Hãy follow và thả tim giúp nha."
                        : "Hãy follow và thả tim giúp " + spokenHost + " nha.";
            } else if (reminderType == 1) {
                text = timeGreeting();
            } else if (reminderType == 2) {
                text = "Anh em qua follow kênh a cộng pê hắc dét gờ chín chín chín giúp với nha.";
            } else {
                text = "Dorami live nhiều game ngẫu nhiên theo tâm trạng nhé.";
            }
            String encoded = android.net.Uri.encode(text);
            String audioUrl = "https://henkeo.net/live/audio-text?v=" + REMINDER_AUDIO_VERSION + "&text=" + encoded;
            addEvent("REMINDER_TEXT: " + text);
            addEvent("REMINDER_URL: " + audioUrl);
            return new Clip(audioUrl, 0, "reminder");
        }
        Clip first = audioQueue.peek();
        if (first == null || "quick".equals(first.kind)) return audioQueue.poll();
        for (int n = 0; n < rotation.length; n++) {
            int slot = (nextSlot + n) % rotation.length;
            Iterator<Clip> it = audioQueue.iterator();
            while (it.hasNext()) {
                Clip clip = it.next();
                if (rotation[slot].equals(clip.kind)) {
                    it.remove(); nextSlot = (slot + 1) % rotation.length; return clip;
                }
            }
        }
        return audioQueue.poll();
    }
    private void playNextAudio() {
        if (speaking || audioLoading || audioPlayer != null || stopping) return;
        Clip next = pollAudio();
        final String audioUrl = next == null ? null : next.url;
        if (audioUrl == null) return;
        audioLoading = true;
        try {
            if (audioPlayer != null) { audioPlayer.release(); audioPlayer = null; }
            String filename = audioUrl.substring(audioUrl.lastIndexOf('/') + 1).split("\\?")[0];
            if (audioUrl.contains("/live/audio-text?")) filename = "reminder-v" + REMINDER_AUDIO_VERSION + "-" + Integer.toHexString(audioUrl.hashCode()) + ".mp3";
            File local = new File(new File(getCacheDir(), "live-audio"), filename);
            if (local.length() > 0) { audioLoading = false; startLocalAudio(local, next.kind); return; }
            new Thread(() -> {
                try {
                    downloadClip(audioUrl, local);
                    runOnMain(() -> { audioLoading = false; startLocalAudio(local, next.kind); });
                } catch (Exception error) {
                    runOnMain(() -> { audioLoading = false; if (!stopping) { setStatus("AUDIO ERROR [" + next.kind + "]: " + error.getMessage()); playNextAudio(); } });
                }
            }).start();
        } catch (Exception error) { audioLoading = false; setStatus("AUDIO ERROR: " + error.getMessage()); handler.post(this::playNextAudio); }
    }
    private void downloadClip(String url, File target) throws java.io.IOException {
        target.getParentFile().mkdirs();
        File temp = File.createTempFile("clip", ".part", target.getParentFile());
        try {
            java.net.URLConnection conn = new URL(url).openConnection();
            conn.setConnectTimeout(10000); conn.setReadTimeout(15000);
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[8192]; int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            if (temp.length() == 0 || (!temp.renameTo(target) && target.length() == 0)) throw new java.io.IOException("MP3 chưa sẵn sàng");
        } finally { temp.delete(); }
    }
    private void startLocalAudio(File local, String kind) {
        if (stopping) return;
        try { audioPlayer = new MediaPlayer(); audioPlayer.setDataSource(local.getAbsolutePath());
            audioPlayer.setOnPreparedListener(player -> {
                try {
                    SharedPreferences prefs = getSharedPreferences("main", MODE_PRIVATE);
                    int rateSeek = prefs.getInt("rate_seek", 55);
                    float speed = 0.75f + (rateSeek / 100f);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        player.setPlaybackParams(player.getPlaybackParams().setSpeed(speed));
                    }
                } catch (Exception error) {
                    setStatus("AUDIO: không chỉnh được tốc độ MP3 - " + error.getMessage());
                }
                SharedPreferences volumePrefs = getSharedPreferences("main", MODE_PRIVATE);
                float voiceVolume = Math.max(0f, Math.min(1f, volumePrefs.getInt("voice_volume", 65) / 100f));
                player.setVolume(voiceVolume, voiceVolume);
                if ("gift".equals(kind) || "member".equals(kind) || "social_join".equals(kind)) addEvent("AUDIO: effect mix VPS bắt đầu cùng voice");
                else addEvent("AUDIO: voice MP3");
                speaking = true;
                player.start();
                if ("reminder".equals(kind)) { reminderIndex++; addEvent("NHẮC: đang phát MP3 VPS"); }
            });
            audioPlayer.setOnCompletionListener(player -> { speaking = false; player.release(); audioPlayer = null; playNextAudio(); });
            audioPlayer.setOnErrorListener((player, what, extra) -> { speaking = false; setStatus("AUDIO ERROR: không phát được file VPS [" + what + "/" + extra + "]"); player.release(); audioPlayer = null; playNextAudio(); return true; });
            audioPlayer.prepareAsync();
        } catch (Exception error) { speaking = false; setStatus("AUDIO ERROR: " + error.getClass().getSimpleName() + " - " + error.getMessage()); if (audioPlayer != null) { audioPlayer.release(); audioPlayer = null; } handler.post(this::playNextAudio); }
    }
    private void runOnMain(Runnable action) { handler.post(action); }
    private void applyVoiceStyle() {
        if (tts == null) return;
        SharedPreferences prefs = getSharedPreferences("main", MODE_PRIVATE);
        int style = prefs.getInt("voice_style", 1);
        float customPitch = 0.5f + prefs.getInt("pitch_seek", 70) / 100f;
        float customRate = 0.5f + prefs.getInt("rate_seek", 55) / 100f;
        if (style == 3) { try { java.util.Set<android.speech.tts.Voice> voices = tts.getVoices(); for (android.speech.tts.Voice voice : voices) { Locale locale = voice.getLocale(); if ("vi".equals(locale.getLanguage()) && ("VN".equals(locale.getCountry()) || locale.toLanguageTag().toLowerCase(Locale.ROOT).contains("south"))) { tts.setVoice(voice); break; } } } catch (Exception error) { setStatus("TTS miền Nam không khả dụng trên máy này"); } }
        tts.setPitch(style == 0 ? customPitch : style == 1 ? Math.max(customPitch, 1.20f) : style == 2 ? Math.max(customPitch, 1.10f) : customPitch);
        tts.setSpeechRate(style == 0 ? customRate : style == 1 ? Math.max(customRate, 1.05f) : style == 2 ? Math.max(customRate, 1.15f) : customRate);
    }
    private String speechName(String name) {
        SharedPreferences cache = getSharedPreferences("main", MODE_PRIVATE);
        String raw = name == null ? "" : name.trim(); String cached = cache.getString("speech_name_" + raw.toUpperCase(Locale.ROOT), null); if (cached != null) return cached;
        String upper = raw.toUpperCase(Locale.ROOT);
        java.util.Map<String, String> known = new java.util.HashMap<>();
        known.put("DORAMI", "Đô ra mi"); known.put("PHUONG", "Phương"); known.put("NGUYEN", "Nguyễn");
        known.put("THAI NGHIEM TUC", "Thái Nghiêm Túc");
        String result = known.containsKey(upper) ? known.get(upper) : raw;
        cache.edit().putString("speech_name_" + upper, result).apply();
        return result;
    }
    private String speakNameInText(String text, String name) { return text.replace(name, speechName(name)); }
    private String speechNameInText(String text, String name) {
        if (text == null || name == null || name.trim().isEmpty()) return text;
        return text.replace(name, speechName(name));
    }
    private void setStatus(String text) {
        SharedPreferences p = getSharedPreferences("main", MODE_PRIVATE);
        String oldLog = p.getString("log", "");
        String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date()) + "  " + text;
        String newLog = (oldLog + "\n" + line).trim();
        String[] lines = newLog.split("\\n");
        if (lines.length > 80) newLog = String.join("\n", Arrays.copyOfRange(lines, lines.length - 80, lines.length));
        p.edit().putString("status", text).putString("log", newLog).apply();
        update(text);
    }
    private void update(String text) { ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION_ID, notification(text)); }
    private Notification notification(String text) { return new Notification.Builder(this, "alerts").setContentTitle("LIVE").setContentText(text).setSmallIcon(android.R.drawable.ic_dialog_info).setOngoing(true).build(); }
    private void createChannel() { if (Build.VERSION.SDK_INT >= 26) ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(new NotificationChannel("alerts", "Live Alerts", NotificationManager.IMPORTANCE_LOW)); }
    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && OVERLAY_EVENT.equals(i.getAction())) { enqueueOverlay(i.getStringExtra("kind"), i.getStringExtra("message")); return START_NOT_STICKY; }
        if (i != null && OVERLAY_START_EDIT.equals(i.getAction())) { overlayEditing = true; if (overlayViews.isEmpty()) { enqueueOverlay("follow", "Mẫu thông báo nổi"); } overlayLog("TOUCH_EDIT_START"); showOverlayQueue(); updateOverlayTouchFlags(); return START_NOT_STICKY; }
        if (i != null && OVERLAY_END_EDIT.equals(i.getAction())) { overlayEditing = false; overlayLog("TOUCH_EDIT_END"); updateOverlayTouchFlags(); return START_NOT_STICKY; }
        if (i != null && OVERLAY_REFRESH.equals(i.getAction())) { clampExistingOverlays(); showOverlayQueue(); return START_NOT_STICKY; }
        if (i != null && OVERLAY_UPDATE_TEXT_SIZE.equals(i.getAction())) { updateOverlayTextSize(i.getIntExtra("size", 18)); return START_NOT_STICKY; }
        if (i == null || !START.equals(i.getAction())) { stopSelf(); return START_NOT_STICKY; }
        return START_NOT_STICKY;
    }
    @Override public void onDestroy() { stopping = true; removeAllOverlays(); handler.removeCallbacks(shareReminder); while (!effects.isEmpty()) releaseEffect(effects.getFirst()); handler.removeCallbacks(uptime); handler.removeCallbacks(reconnectTask); getSharedPreferences("main", MODE_PRIVATE).edit().putBoolean("running", false).putString("status", "Đã dừng").apply(); if (socket != null) { socket.cancel(); socket = null; } http.dispatcher().executorService().shutdown(); preloadExecutor.shutdownNow(); if (audioPlayer != null) { audioPlayer.release(); audioPlayer = null; } if (tts != null) { tts.stop(); tts.shutdown(); } if (soundPool != null) { soundPool.release(); soundPool = null; } super.onDestroy(); }
    @Nullable @Override public android.os.IBinder onBind(Intent intent) { return null; }
}
