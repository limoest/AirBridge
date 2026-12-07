package dev.limoest.airbridge;

import android.content.Context;
import android.content.SharedPreferences;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

public final class TransferHistory {
    private static final String PREF = "airbridge_history";
    private static final String KEY = "records";
    private static final int MAX_ITEMS = 50;
    private static final Map<String, String[]> PENDING_URIS = new HashMap<>();
    private static final Map<String, String[]> PENDING_SEND_URIS = new HashMap<>();

    public static final class Record {
        public long timestamp;
        public String direction; // "send" or "recv"
        public String peerName;
        public String label;
        public long bytes;
        public double speedMbps;
        public boolean ok;
        public String error;
        public String uri;
        public String mime;

        public String timeText() {
            return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(timestamp));
        }
    }

    public static synchronized void add(
            Context ctx,
            String direction,
            String peerName,
            String label,
            long bytes,
            double speedMbps,
            boolean ok,
            String error) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            JSONArray old = new JSONArray(sp.getString(KEY, "[]"));
            JSONArray next = new JSONArray();
            JSONObject item = new JSONObject();
            item.put("ts", System.currentTimeMillis());
            item.put("dir", direction);
            item.put("peer", peerName != null ? peerName : "Apple 设备");
            item.put("label", label != null ? label : "文件");
            item.put("bytes", bytes);
            item.put("speed", speedMbps);
            item.put("ok", ok);
            item.put("err", error != null ? error : "");
            if ("recv".equals(direction) && ok && label != null) {
                String[] pending = PENDING_URIS.remove(label);
                if (pending == null && !PENDING_URIS.isEmpty()) {
                    String firstKey = PENDING_URIS.keySet().iterator().next();
                    pending = PENDING_URIS.remove(firstKey);
                }
                if (pending != null) {
                    item.put("uri", pending[0]);
                    item.put("mime", pending[1]);
                }
            } else if ("send".equals(direction) && ok && label != null) {
                String[] pending = PENDING_SEND_URIS.remove(label);
                if (pending == null && !PENDING_SEND_URIS.isEmpty()) {
                    String firstKey = PENDING_SEND_URIS.keySet().iterator().next();
                    pending = PENDING_SEND_URIS.remove(firstKey);
                }
                if (pending != null) {
                    item.put("uri", pending[0]);
                    item.put("mime", pending[1]);
                }
            }
            next.put(item);
            for (int i = 0; i < old.length() && next.length() < MAX_ITEMS; i++) {
                next.put(old.getJSONObject(i));
            }
            sp.edit().putString(KEY, next.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static synchronized void rememberPendingSend(String fileName, String uri, String mime) {
        if (fileName == null || fileName.isEmpty() || uri == null || uri.isEmpty()) return;
        PENDING_SEND_URIS.put(fileName, new String[]{uri, mime != null ? mime : "*/*"});
    }

    public static synchronized void attachUri(Context ctx, String fileName, String uri, String mime) {
        if (uri == null || uri.isEmpty()) return;
        String safeMime = mime != null ? mime : "*/*";
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY, "[]"));
            long now = System.currentTimeMillis();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if (!"recv".equals(o.optString("dir")) || !o.optBoolean("ok", true)) continue;
                if (!o.optString("uri", "").isEmpty()) continue;
                String lbl = o.optString("label", "");
                boolean recent = Math.abs(now - o.optLong("ts", 0)) < 30_000L;
                if (lbl.equals(fileName) || recent) {
                    o.put("uri", uri);
                    o.put("mime", safeMime);
                    sp.edit().putString(KEY, arr.toString()).apply();
                    return;
                }
            }
            if (fileName != null && !fileName.isEmpty()) {
                PENDING_URIS.put(fileName, new String[]{uri, safeMime});
            }
        } catch (Exception ignored) {
        }
    }

    public static synchronized List<Record> list(Context ctx) {
        List<Record> out = new ArrayList<>();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Record r = new Record();
                r.timestamp = o.optLong("ts", 0);
                r.direction = o.optString("dir", "recv");
                r.peerName = o.optString("peer", "Apple 设备");
                r.label = o.optString("label", "文件");
                r.bytes = o.optLong("bytes", 0);
                r.speedMbps = o.optDouble("speed", 0.0);
                r.ok = o.optBoolean("ok", true);
                r.error = o.optString("err", "");
                r.uri = o.optString("uri", "");
                r.mime = o.optString("mime", "");
                out.add(r);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static synchronized void clear(Context ctx) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, "[]").apply();
    }
}
