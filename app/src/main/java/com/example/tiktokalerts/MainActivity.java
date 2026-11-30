package com.example.tiktokalerts;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.provider.Settings;
import android.widget.FrameLayout;
import java.util.ArrayDeque;
import android.content.pm.PackageManager;
import android.content.pm.ActivityInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.widget.Button;
import android.widget.EditText;
import android.widget.CheckBox;
import android.content.ActivityNotFoundException;
import java.io.OutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import android.text.TextWatcher;
import android.text.Editable;
import android.widget.ImageView;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.net.URL;
import java.util.concurrent.Executors;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Spinner;
import android.text.method.ScrollingMovementMethod;
import android.widget.SeekBar;
import android.speech.tts.TextToSpeech;
import android.media.MediaPlayer;
import java.io.File;
import org.json.JSONObject;
import android.app.AlertDialog;
import android.net.Uri;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Locale;
import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {
    private EditText account, hostName;
    private Switch tts;
    private Spinner voiceStyle;
    private SeekBar pitchSeek, rateSeek;
    private TextView status, uptime, detail, log, liveState, events, pitchLabel, rateLabel, voiceVolumeLabel, effectVolumeLabel;
    private SeekBar voiceVolumeSeek, effectVolumeSeek;
    private ImageView giftIcon;
    private Switch overlayEnabled;
    private View overlayAdjustments;
    private TextView overlayText;
    private final ArrayDeque<String> overlayQueue = new ArrayDeque<>();
    private boolean overlayShowing;
    private float overlayDownX, overlayDownY;
    private int overlayTextSize;
    private final BroadcastReceiver overlayReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String message = intent.getStringExtra("message");
            // Overlay is owned by AlertService; Activity only keeps settings UI.
        }
    };
    private final Handler handler = new Handler();
    private long startedAt;
    private android.widget.ScrollView mainScroll;
    private int savedScrollY;
    private String lastGiftIconUrl = "";
    private Bitmap cachedGiftBitmap;
    private String cachedGiftBitmapUrl = "";
    private int giftIconRequestToken;
    private boolean activityDestroyed;
    private final java.util.concurrent.ExecutorService iconExecutor = Executors.newSingleThreadExecutor();
    private android.app.Dialog versionDialog;
    private final Runnable statusPoll = new Runnable() {
        @Override public void run() {
            SharedPreferences p = getSharedPreferences("main", MODE_PRIVATE);
            String current = p.getString("status", "Chưa chạy");
            if (!status.getText().toString().equals("● " + current)) status.setText("● " + current);
            String logText = p.getString("log", "Chưa có nhật ký"); String[] logLines = logText.split("\\n"); StringBuilder newestFirst = new StringBuilder(); for (int i = logLines.length - 1; i >= 0; i--) { if (logLines[i].trim().isEmpty()) continue; if (newestFirst.length() > 0) newestFirst.append("\n"); newestFirst.append(logLines[i]); } String logValue = newestFirst.toString(); if (!logValue.contentEquals(log.getText())) log.setText(logValue);
            String liveValue = "LIVE: " + p.getString("live_state", "Chưa xác định") + "\nNgười xem: " + p.getString("viewer_count", "--"); if (!liveValue.contentEquals(liveState.getText())) liveState.setText(liveValue);
            String eventsValue = p.getString("events", "Chưa nhận event LIVE"); if (!eventsValue.contentEquals(events.getText())) events.setText(eventsValue);
            loadGiftIcon(p.getString("gift_icon_url", ""));
            String detailValue = "Relay cố định: wss://henkeo.net/live/ws\nTikTok username: " + p.getString("account", "") + "\n" + current; if (!detailValue.contentEquals(detail.getText())) detail.setText(detailValue);
            if (p.getBoolean("running", false)) handler.postDelayed(this, 1000);
        }
    };
    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (startedAt > 0) {
                long seconds = (System.currentTimeMillis() - startedAt) / 1000;
                uptime.setText(String.format("Thời gian hoạt động: %02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60));
                handler.postDelayed(this, 1000);
            }
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state); setContentView(R.layout.activity_main);
        mainScroll = findViewById(R.id.mainScroll); savedScrollY = state != null ? state.getInt("overlay_scroll_y", getSharedPreferences("main", MODE_PRIVATE).getInt("overlay_scroll_y", 0)) : getSharedPreferences("main", MODE_PRIVATE).getInt("overlay_scroll_y", 0); mainScroll.post(() -> mainScroll.scrollTo(0, savedScrollY));
        account = findViewById(R.id.account); hostName = findViewById(R.id.hostName);
        tts = findViewById(R.id.tts); voiceStyle = findViewById(R.id.voiceStyle); pitchSeek = findViewById(R.id.pitchSeek); rateSeek = findViewById(R.id.rateSeek); voiceVolumeSeek = findViewById(R.id.voiceVolumeSeek); effectVolumeSeek = findViewById(R.id.effectVolumeSeek); voiceVolumeLabel = findViewById(R.id.voiceVolumeLabel); effectVolumeLabel = findViewById(R.id.effectVolumeLabel); pitchLabel = findViewById(R.id.pitchLabel); rateLabel = findViewById(R.id.rateLabel); status = findViewById(R.id.status); uptime = findViewById(R.id.uptime); detail = findViewById(R.id.detail); log = findViewById(R.id.log); liveState = findViewById(R.id.liveState); events = findViewById(R.id.events); giftIcon = findViewById(R.id.giftIcon);
        Button start = findViewById(R.id.start); Button stop = findViewById(R.id.stop); Button clearLog = findViewById(R.id.clearLog); Button clearEvents = findViewById(R.id.clearEvents);
        SharedPreferences p = getSharedPreferences("main", MODE_PRIVATE);
        checkAppVersion();
        account.setText(p.getString("account", "phzg999")); hostName.setText(p.getString("host_name", "")); setupOverlay(p); tts.setChecked(p.getBoolean("tts", true)); voiceStyle.setSelection(p.getInt("voice_style", 1)); pitchSeek.setProgress(p.getInt("pitch_seek", 70)); rateSeek.setProgress(p.getInt("rate_seek", 55)); voiceVolumeSeek.setProgress(p.getInt("voice_volume", 65)); effectVolumeSeek.setProgress(p.getInt("effect_volume", 90)); updateVoiceLabels(); updateVolumeLabels();
        hostName.setOnFocusChangeListener((view, hasFocus) -> { if (!hasFocus) saveHostName(p); });
        voiceStyle.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() { public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) { p.edit().putInt("voice_style", position).apply(); updateVoiceLabels(); } public void onNothingSelected(android.widget.AdapterView<?> parent) {} });
        SeekBar.OnSeekBarChangeListener voiceListener = new SeekBar.OnSeekBarChangeListener() { public void onProgressChanged(SeekBar bar, int value, boolean fromUser) { if (fromUser) { p.edit().putInt(bar.getId() == R.id.pitchSeek ? "pitch_seek" : "rate_seek", value).apply(); updateVoiceLabels(); } } public void onStartTrackingTouch(SeekBar bar) {} public void onStopTrackingTouch(SeekBar bar) {} };
        pitchSeek.setOnSeekBarChangeListener(voiceListener); rateSeek.setOnSeekBarChangeListener(voiceListener);
        SeekBar.OnSeekBarChangeListener volumeListener = new SeekBar.OnSeekBarChangeListener() { public void onProgressChanged(SeekBar bar, int value, boolean fromUser) { if (fromUser) p.edit().putInt(bar.getId() == R.id.voiceVolumeSeek ? "voice_volume" : "effect_volume", Math.max(0, Math.min(100, value))).apply(); updateVolumeLabels(); } public void onStartTrackingTouch(SeekBar bar) {} public void onStopTrackingTouch(SeekBar bar) {} };
        voiceVolumeSeek.setOnSeekBarChangeListener(volumeListener); effectVolumeSeek.setOnSeekBarChangeListener(volumeListener);
        findViewById(R.id.testVoice).setOnClickListener(v -> { final TextToSpeech[] preview = new TextToSpeech[1]; preview[0] = new TextToSpeech(this, result -> { if (result == TextToSpeech.SUCCESS) { preview[0].setLanguage(Locale.forLanguageTag("vi-VN")); int style = voiceStyle.getSelectedItemPosition(); float pitch = 0.5f + pitchSeek.getProgress() / 100f; float rate = 0.5f + rateSeek.getProgress() / 100f; preview[0].setPitch(style == 1 ? Math.max(pitch, 1.20f) : style == 2 ? Math.max(pitch, 1.10f) : pitch); preview[0].setSpeechRate(style == 1 ? Math.max(rate, 1.05f) : style == 2 ? Math.max(rate, 1.15f) : rate); preview[0].speak("Xin chào, đây là giọng đọc thử", TextToSpeech.QUEUE_FLUSH, null, "preview"); } }); });
        if (p.getBoolean("running", false)) { startedAt = System.currentTimeMillis(); status.setText("● " + p.getString("status", "Đang chạy nền")); log.setText(newestFirst(p.getString("log", "Chưa có nhật ký"))); log.setMovementMethod(ScrollingMovementMethod.getInstance()); handler.post(clock); handler.post(statusPoll); } else { detail.setText("Relay cố định: wss://henkeo.net/live/ws\nTikTok username: " + p.getString("account", "") + "\nChưa chạy"); log.setText(newestFirst(p.getString("log", "Chưa có nhật ký"))); log.setMovementMethod(ScrollingMovementMethod.getInstance()); }
        start.setOnClickListener(v -> startAlerts(p));
        stop.setOnClickListener(v -> stopAlerts());
        clearLog.setOnClickListener(v -> { p.edit().remove("log").apply(); log.setText("Đã xóa nhật ký"); });
        clearEvents.setOnClickListener(v -> { p.edit().remove("events").apply(); events.setText("Đã xóa lịch sử event"); });
    }

    private static final int OVERLAY_EXPORT_REQUEST = 701;
    private static final int OVERLAY_IMPORT_REQUEST = 702;
    private void exportOverlayConfig() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT); intent.setType("application/json"); intent.putExtra(Intent.EXTRA_TITLE, "live-overlay-config.json"); startActivityForResult(intent, OVERLAY_EXPORT_REQUEST);
    }
    private void importOverlayConfig() { Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT); intent.setType("application/json"); intent.addCategory(Intent.CATEGORY_OPENABLE); startActivityForResult(intent, OVERLAY_IMPORT_REQUEST); }
    private JSONObject overlayConfig(SharedPreferences p) throws Exception {
        JSONObject out = new JSONObject().put("version", 1).put("account", p.getString("account", "")).put("host_name", p.getString("host_name", "")).put("overlay_enabled", p.getBoolean("overlay_enabled", true)).put("overlay_count", Math.max(1, Math.min(9, p.getInt("overlay_count", 1)))).put("overlay_text_size", p.getInt("overlay_text_size", 18)).put("overlay_orientation", p.getString("overlay_orientation", "portrait"));
        org.json.JSONArray kinds = new org.json.JSONArray(); for (String kind : new String[]{"gift", "like", "follow", "share", "member"}) if (p.getBoolean("overlay_kind_" + kind, !"member".equals(kind))) kinds.put(kind); out.put("enabled_kinds", kinds); org.json.JSONArray portrait = new org.json.JSONArray(), landscape = new org.json.JSONArray(); for (int i = 0; i < 9; i++) { portrait.put(new JSONObject().put("x", p.getInt("overlay_portrait_position_" + i + "_x", p.getInt("overlay_position_" + i + "_x", 20))).put("y", p.getInt("overlay_portrait_position_" + i + "_y", p.getInt("overlay_position_" + i + "_y", 100 + i * 90)))); landscape.put(new JSONObject().put("x", p.getInt("overlay_landscape_position_" + i + "_x", p.getInt("overlay_position_" + i + "_x", 20))).put("y", p.getInt("overlay_landscape_position_" + i + "_y", p.getInt("overlay_position_" + i + "_y", 100 + i * 90)))); } out.put("portrait_positions", portrait).put("landscape_positions", landscape); return out;
    }
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) { super.onActivityResult(requestCode, resultCode, data); if (resultCode != RESULT_OK || data == null || data.getData() == null) return; try { if (requestCode == OVERLAY_EXPORT_REQUEST) { try (OutputStream out = getContentResolver().openOutputStream(data.getData())) { out.write(overlayConfig(getSharedPreferences("main", MODE_PRIVATE)).toString(2).getBytes(StandardCharsets.UTF_8)); } addEventLog("OVERLAY_SETTINGS_EXPORTED"); } else if (requestCode == OVERLAY_IMPORT_REQUEST) { String json; try (InputStream in = getContentResolver().openInputStream(data.getData())) { json = new String(in.readAllBytes(), StandardCharsets.UTF_8); } JSONObject cfg = new JSONObject(json); if (cfg.optInt("version", -1) != 1 || cfg.optInt("overlay_count", 0) < 1 || cfg.optInt("overlay_count", 0) > 9 || !cfg.has("enabled_kinds")) throw new IllegalArgumentException("Cấu hình không hợp lệ"); SharedPreferences.Editor e = getSharedPreferences("main", MODE_PRIVATE).edit().putString("account", cfg.optString("account", getSharedPreferences("main", MODE_PRIVATE).getString("account", ""))).putString("host_name", cfg.optString("host_name", getSharedPreferences("main", MODE_PRIVATE).getString("host_name", ""))).putBoolean("overlay_enabled", cfg.optBoolean("overlay_enabled", true)).putInt("overlay_count", cfg.optInt("overlay_count", 1)).putInt("overlay_text_size", cfg.optInt("overlay_text_size", 18)).putString("overlay_orientation", cfg.optString("overlay_orientation", "portrait")); for (String kind : new String[]{"gift", "like", "follow", "share", "member"}) e.putBoolean("overlay_kind_" + kind, false); org.json.JSONArray kinds = cfg.getJSONArray("enabled_kinds"); for (int i = 0; i < kinds.length(); i++) { String kind = kinds.getString(i); if (!java.util.Arrays.asList("gift", "like", "follow", "share", "member").contains(kind)) throw new IllegalArgumentException("Loại event không hợp lệ"); e.putBoolean("overlay_kind_" + kind, true); } org.json.JSONArray positions = cfg.optJSONArray("positions"); org.json.JSONArray portraitPositions = cfg.optJSONArray("portrait_positions"); org.json.JSONArray landscapePositions = cfg.optJSONArray("landscape_positions"); if (portraitPositions == null) portraitPositions = positions; if (landscapePositions == null) landscapePositions = positions; if (portraitPositions != null) for (int i = 0; i < Math.min(9, portraitPositions.length()); i++) { JSONObject pos = portraitPositions.getJSONObject(i); e.putInt("overlay_portrait_position_" + i + "_x", pos.optInt("x", 20)).putInt("overlay_portrait_position_" + i + "_y", pos.optInt("y", 100 + i * 90)); } if (landscapePositions != null) for (int i = 0; i < Math.min(9, landscapePositions.length()); i++) { JSONObject pos = landscapePositions.getJSONObject(i); e.putInt("overlay_landscape_position_" + i + "_x", pos.optInt("x", 20)).putInt("overlay_landscape_position_" + i + "_y", pos.optInt("y", 100 + i * 90)); } e.apply(); addEventLog("OVERLAY_SETTINGS_IMPORTED"); startService(new Intent(this, AlertService.class).setAction(AlertService.OVERLAY_REFRESH)); } } catch (Exception error) { addEventLog("OVERLAY_CONFIG_INVALID"); Toast.makeText(this, "Không thể nhập cấu hình: " + error.getMessage(), Toast.LENGTH_LONG).show(); } }
    private void setupOverlay(SharedPreferences p) {
        overlayEnabled = findViewById(R.id.overlayEnabled); overlayAdjustments = findViewById(R.id.overlayAdjustments);
        findViewById(R.id.overlayExport).setOnClickListener(v -> exportOverlayConfig()); findViewById(R.id.overlayImport).setOnClickListener(v -> importOverlayConfig());
        overlayTextSize = p.getInt("overlay_text_size", 18); overlayEnabled.setChecked(p.getBoolean("overlay_enabled", true));
        overlayAdjustments.setVisibility(overlayEnabled.isChecked() ? View.VISIBLE : View.GONE);
        overlayEnabled.setOnCheckedChangeListener((button, checked) -> { p.edit().putBoolean("overlay_enabled", checked).apply(); overlayAdjustments.setVisibility(checked ? View.VISIBLE : View.GONE); addEventLog(checked ? "OVERLAY_ENABLED" : "OVERLAY_DISABLED"); });
        TextView countValue = findViewById(R.id.overlayCountValue); int[] countState = {Math.max(1, Math.min(9, p.getInt("overlay_count", 1)))}; countValue.setText("Số lượng: " + countState[0]);
        View.OnClickListener countChange = v -> { int next = countState[0] + (v.getId() == R.id.overlayCountPlus ? 1 : -1); countState[0] = Math.max(1, Math.min(9, next)); countValue.setText("Số lượng: " + countState[0]); p.edit().putInt("overlay_count", countState[0]).apply(); addEventLog("OVERLAY_COUNT_CHANGED"); startService(new Intent(this, AlertService.class).setAction(AlertService.OVERLAY_REFRESH)); }; findViewById(R.id.overlayCountMinus).setOnClickListener(countChange); findViewById(R.id.overlayCountPlus).setOnClickListener(countChange);
        TextView textSizeValue = findViewById(R.id.overlayTextSizeValue); textSizeValue.setText("Cỡ chữ: " + overlayTextSize); View.OnClickListener textSizeChange = v -> { overlayTextSize = Math.max(12, Math.min(36, overlayTextSize + (v.getId() == R.id.overlayTextSizePlus ? 2 : -2))); textSizeValue.setText("Cỡ chữ: " + overlayTextSize); p.edit().putInt("overlay_text_size", overlayTextSize).apply(); startService(new Intent(this, AlertService.class).setAction(AlertService.OVERLAY_UPDATE_TEXT_SIZE).putExtra("size", overlayTextSize)); }; findViewById(R.id.overlayTextSizeMinus).setOnClickListener(textSizeChange); findViewById(R.id.overlayTextSizePlus).setOnClickListener(textSizeChange);
        findViewById(R.id.overlayCustomize).setOnClickListener(v -> { overlayAdjustments.setVisibility(overlayAdjustments.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE); });
        findViewById(R.id.overlayEditPosition).setOnClickListener(v -> { boolean editing = Boolean.TRUE.equals(v.getTag()); v.setTag(!editing); Intent action = new Intent(this, AlertService.class).setAction(editing ? AlertService.OVERLAY_END_EDIT : AlertService.OVERLAY_START_EDIT); startService(action); ((Button)v).setText(editing ? "CHỈNH VỊ TRÍ" : "XONG"); });
        CheckBox gift = findViewById(R.id.overlayGift), like = findViewById(R.id.overlayLike), follow = findViewById(R.id.overlayFollow), share = findViewById(R.id.overlayShare), chat = findViewById(R.id.overlayChat), member = findViewById(R.id.overlayMember); gift.setChecked(p.getBoolean("overlay_kind_gift", true)); like.setChecked(p.getBoolean("overlay_kind_like", true)); follow.setChecked(p.getBoolean("overlay_kind_follow", true)); share.setChecked(p.getBoolean("overlay_kind_share", true)); chat.setChecked(p.getBoolean("overlay_kind_chat", false)); member.setChecked(p.getBoolean("overlay_kind_member", false));
        android.widget.CompoundButton.OnCheckedChangeListener kinds = (button, checked) -> { String key = button == gift ? "gift" : button == like ? "like" : button == follow ? "follow" : button == share ? "share" : button == chat ? "chat" : "member"; p.edit().putBoolean("overlay_kind_" + key, checked).apply(); addEventLog(checked ? "OVERLAY_KIND_ENABLED" : "OVERLAY_KIND_DISABLED"); }; gift.setOnCheckedChangeListener(kinds); like.setOnCheckedChangeListener(kinds); follow.setOnCheckedChangeListener(kinds); share.setOnCheckedChangeListener(kinds);
        findViewById(R.id.overlayTest).setOnClickListener(v -> { String kind = gift.isChecked() ? "gift" : like.isChecked() ? "like" : follow.isChecked() ? "follow" : share.isChecked() ? "share" : ""; if (kind.isEmpty()) { addEventLog("OVERLAY_CONFIG_INVALID"); Toast.makeText(this, "Hãy bật ít nhất một loại thông báo", Toast.LENGTH_SHORT).show(); return; } if (!overlayEnabled.isChecked()) { Toast.makeText(this, "Hãy bật thông báo nổi trước", Toast.LENGTH_SHORT).show(); return; } if (!Settings.canDrawOverlays(this)) { addEventLog("OVERLAY_WAITING_PERMISSION"); startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))); } Intent test = new Intent(this, AlertService.class).setAction(AlertService.OVERLAY_EVENT).putExtra("kind", kind).putExtra("message", "Ví dụ thông báo: người xem đã " + ("gift".equals(kind) ? "tặng quà" : "like".equals(kind) ? "thả tim" : kind)); startService(test); addEventLog("OVERLAY_TEST"); });
        // Text size and count controls are handled by the dedicated listeners above.
        findViewById(R.id.overlayPortrait).setOnClickListener(v -> { p.edit().putString("overlay_orientation", "portrait").apply(); setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT); startService(new Intent(this, AlertService.class).setAction(AlertService.OVERLAY_REFRESH)); });
        findViewById(R.id.overlayLandscape).setOnClickListener(v -> { p.edit().putString("overlay_orientation", "landscape").apply(); setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE); startService(new Intent(this, AlertService.class).setAction(AlertService.OVERLAY_REFRESH)); });
    }
    private void enqueueOverlay(String message) { /* Overlay is owned by AlertService. */ }
    private void showNextOverlay() {
        if (overlayQueue.isEmpty() || !overlayEnabled.isChecked()) { overlayShowing = false; return; }
        overlayShowing = true; addEventLog("OVERLAY_SHOW");
        if (overlayText == null) {
            overlayText = new TextView(this); overlayText.setTextColor(Color.WHITE); overlayText.setTextSize(overlayTextSize); overlayText.setGravity(Gravity.CENTER); overlayText.setPadding(24, 12, 24, 12);
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xEE7B1FA2, 0xEE1565C0}); bg.setCornerRadius(28); overlayText.setBackground(bg); overlayText.setShadowLayer(8, 2, 3, Color.BLACK);
            overlayText.setRotation("landscape".equals(getSharedPreferences("main", MODE_PRIVATE).getString("overlay_orientation", "portrait")) ? 90f : 0f);
            overlayText.setOnTouchListener((v, e) -> { if (e.getAction() == MotionEvent.ACTION_DOWN) { overlayDownX = e.getRawX(); overlayDownY = e.getRawY(); return true; } return true; });
        }
        overlayText.setText(overlayQueue.poll()); overlayText.setVisibility(View.VISIBLE);
        if (Settings.canDrawOverlays(this)) {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (overlayText.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) overlayText.getParent()).removeView(overlayText);
            if (overlayText.getParent() == null) { WindowManager.LayoutParams lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, android.graphics.PixelFormat.TRANSLUCENT); lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL; lp.y = 100; wm.addView(overlayText, lp); }
        } else { ((FrameLayout) findViewById(android.R.id.content)).addView(overlayText, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL)); startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))); }
        handler.postDelayed(() -> { overlayText.setVisibility(View.GONE); addEventLog("OVERLAY_HIDE"); overlayShowing = false; showNextOverlay(); }, 3500);
    }
    private void addEventLog(String text) { SharedPreferences p = getSharedPreferences("main", MODE_PRIVATE); p.edit().putString("log", p.getString("log", "") + "\n" + text).apply(); }
    private int installedVersionCode() { return BuildConfig.VERSION_CODE; }
    private String installedVersionName() { return BuildConfig.VERSION_NAME; }
    private static final String VERSION_API = "https://henkeo.net/live/version.json";
    private void checkAppVersion() {
        showVersionCheckingOverlay();
        status.setText("● Đang kiểm tra phiên bản...");
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new URL(VERSION_API).openConnection();
                connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
                int code = connection.getResponseCode();
                StringBuilder body = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) { String line; while ((line = reader.readLine()) != null) body.append(line); }
                JSONObject version = new JSONObject(body.toString());
                int serverCode = version.optInt("version_code", -1);
                String apkUrl = version.optString("apk_url", "");
                runOnUiThread(() -> {
                    if (serverCode == installedVersionCode()) { closeVersionCheckingOverlay(); status.setText("● Phiên bản đã khớp: " + version.optString("version_name", "")); }
                    else if (serverCode > installedVersionCode()) showUpdateDialog(serverCode, version.optString("version_name", "mới"), apkUrl);
                    else { closeVersionCheckingOverlay(); status.setText("● Server chưa cập nhật mã phiên bản"); }
                });
            } catch (Exception error) { runOnUiThread(() -> { closeVersionCheckingOverlay(); status.setText("● Không kiểm tra được phiên bản: " + error.getMessage()); }); }
        });
    }
    private void showVersionCheckingOverlay() {
        if (isFinishing()) return;
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        box.setPadding(48, 42, 48, 42);
        android.widget.ProgressBar spinner = new android.widget.ProgressBar(this);
        android.widget.TextView text = new android.widget.TextView(this);
        text.setText("Đang kiểm tra phiên bản...\nVui lòng chờ một chút");
        text.setTextSize(17);
        text.setGravity(android.view.Gravity.CENTER);
        text.setPadding(0, 20, 0, 0);
        box.addView(spinner, new android.widget.LinearLayout.LayoutParams(-2, -2));
        box.addView(text, new android.widget.LinearLayout.LayoutParams(-2, -2));
        versionDialog = new AlertDialog.Builder(this).setView(box).setCancelable(false).create();
        versionDialog.show();
    }
    private void closeVersionCheckingOverlay() {
        if (versionDialog != null && versionDialog.isShowing()) versionDialog.dismiss();
    }
    private void showUpdateDialog(int serverCode, String serverName, String apkUrl) {
        closeVersionCheckingOverlay();
        new AlertDialog.Builder(this).setTitle("Có phiên bản mới").setMessage("APK đang dùng: " + installedVersionCode() + "\nServer: " + serverCode + " (" + serverName + ")\n\nNhắn admin kêu up file mới lên nếu server chưa có APK đúng mã.").setPositiveButton("Tải APK", (dialog, which) -> { if (apkUrl.startsWith("http")) startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl))); }).setNegativeButton("Để sau", null).show();
    }

    private String newestFirst(String logText) {
        String[] lines = logText == null ? new String[0] : logText.split("\\n");
        StringBuilder result = new StringBuilder();
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].trim().isEmpty()) continue;
            if (result.length() > 0) result.append('\n');
            result.append(lines[i]);
        }
        return result.length() == 0 ? "Chưa có nhật ký" : result.toString();
    }

    private void saveHostName(SharedPreferences p) {
        String host = hostName.getText().toString().trim();
        String previous = p.getString("host_name", "");
        if (!host.equals(previous)) {
            p.edit().putString("host_name", host).apply();
            deleteReminderCache();
        }
    }
    private void deleteReminderCache() {
        File dir = new File(getCacheDir(), "live-audio");
        File[] files = dir.listFiles((directory, name) -> name.startsWith("reminder-") && name.endsWith(".mp3"));
        if (files != null) for (File file : files) file.delete();
    }
    private void startAlerts(SharedPreferences p) {
        String accountId = account.getText().toString().trim().replaceFirst("^@", "");
        saveHostName(p);
        String host = hostName.getText().toString().trim();
        if (accountId.isEmpty()) { status.setText("● Hãy nhập username TikTok"); return; }
        p.edit().putString("account", accountId).putString("host_name", host).putBoolean("tts", tts.isChecked()).putBoolean("running", false).apply();
        stopService(new Intent(this, AlertService.class));
        handler.removeCallbacks(clock); handler.removeCallbacks(statusPoll);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 8);
        Intent i = new Intent(this, AlertService.class); i.setAction(AlertService.START); new Handler().postDelayed(() -> startForegroundService(i), 250);
        startedAt = System.currentTimeMillis(); status.setText("● Đang khởi động kết nối..."); detail.setText("Đang kiểm tra relay và username TikTok..."); speakConfirmation("Đã bắt đầu theo dõi LIVE"); handler.post(clock); handler.post(statusPoll);
    }
    private void speakConfirmation(String text) {
        int resource = text.contains("ngừng") ? R.raw.confirmation_stop : R.raw.confirmation_start;
        try {
            MediaPlayer player = MediaPlayer.create(this, resource);
            if (player == null) return;
            float volume = Math.max(0f, Math.min(1f, getSharedPreferences("main", MODE_PRIVATE).getInt("voice_volume", 65) / 100f));
            player.setVolume(volume, volume);
            player.setOnCompletionListener(MediaPlayer::release);
            player.setOnErrorListener((failed, what, extra) -> { failed.release(); return true; });
            player.start();
        } catch (RuntimeException error) { status.setText("● Không phát được audio xác nhận: " + error.getMessage()); }
    }
    private void updateVolumeLabels() {
        if (voiceVolumeLabel != null) voiceVolumeLabel.setText("Âm lượng voice: " + voiceVolumeSeek.getProgress() + "%");
        if (effectVolumeLabel != null) effectVolumeLabel.setText("Âm lượng effect: " + effectVolumeSeek.getProgress() + "%");
    }
    private void updateVoiceLabels() {
        if (pitchLabel == null || rateLabel == null) return;
        float pitch = 0.5f + pitchSeek.getProgress() / 100f;
        float rate = 0.5f + rateSeek.getProgress() / 100f;
        pitchLabel.setText(String.format(Locale.US, "Cao độ: %.2f", pitch));
        rateLabel.setText(String.format(Locale.US, "Tốc độ: %.2f", rate));
    }
    private void loadGiftIcon(String iconUrl) {
        if (iconUrl == null || !iconUrl.startsWith("http")) { if (!lastGiftIconUrl.isEmpty()) { lastGiftIconUrl = ""; cachedGiftBitmap = null; giftIcon.setVisibility(ImageView.GONE); } return; }
        if (iconUrl.equals(lastGiftIconUrl)) return;
        lastGiftIconUrl = iconUrl; final int requestToken = ++giftIconRequestToken; if (cachedGiftBitmap != null && iconUrl.equals(cachedGiftBitmapUrl)) { giftIcon.setImageBitmap(cachedGiftBitmap); giftIcon.setVisibility(ImageView.VISIBLE); return; }
        iconExecutor.execute(() -> { try { java.net.URLConnection connection = new URL(iconUrl).openConnection(); connection.setConnectTimeout(5000); connection.setReadTimeout(5000); Bitmap bitmap = BitmapFactory.decodeStream(connection.getInputStream()); if (bitmap != null) { runOnUiThread(() -> { if (activityDestroyed || requestToken != giftIconRequestToken || !iconUrl.equals(lastGiftIconUrl)) return; cachedGiftBitmap = bitmap; cachedGiftBitmapUrl = iconUrl; giftIcon.setImageBitmap(bitmap); giftIcon.setVisibility(ImageView.VISIBLE); }); } } catch (Exception ignored) {} });
    }
    private void stopAlerts() { stopService(new Intent(this, AlertService.class)); speakConfirmation("Đã ngừng theo dõi LIVE"); startedAt = 0; handler.removeCallbacks(clock); handler.removeCallbacks(statusPoll); status.setText("● Đã dừng"); detail.setText("Đã dừng WebSocket và TTS"); uptime.setText("Thời gian hoạt động: 00:00:00"); }
    @Override protected void onSaveInstanceState(Bundle outState) { if (mainScroll != null) { savedScrollY = mainScroll.getScrollY(); getSharedPreferences("main", MODE_PRIVATE).edit().putInt("overlay_scroll_y", savedScrollY).apply(); outState.putInt("overlay_scroll_y", savedScrollY); } super.onSaveInstanceState(outState); }
    @Override protected void onResume() {
        super.onResume();
        if (getSharedPreferences("main", MODE_PRIVATE).getBoolean("running", false)) { handler.removeCallbacks(statusPoll); handler.post(statusPoll); startService(new Intent(this, AlertService.class).setAction(AlertService.OVERLAY_REFRESH)); }
        androidx.core.content.ContextCompat.registerReceiver(this, overlayReceiver,
                new IntentFilter(AlertService.OVERLAY_EVENT), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
    }
    @Override protected void onPause() { handler.removeCallbacks(statusPoll); unregisterReceiver(overlayReceiver); super.onPause(); }
    @Override protected void onDestroy() { activityDestroyed = true; giftIconRequestToken++; iconExecutor.shutdownNow(); closeVersionCheckingOverlay(); handler.removeCallbacksAndMessages(null); super.onDestroy(); }
}
