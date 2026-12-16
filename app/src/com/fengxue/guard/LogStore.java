package com.fengxue.guard;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 事件与统计的轻量持久化（SharedPreferences + JSON，无需数据库） */
public final class LogStore {

    private static final String SP = "fengxue";
    private static final String KEY_EVENTS = "events";
    private static final String KEY_BLOCKED = "blocked";
    private static final String KEY_SCANNED = "scanned";
    private static final int MAX_EVENTS = 300;

    public static final class Event {
        public long time;
        public String tag;
        public String text;
        public int level; // 0 信息 1 警告 2 危险
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static synchronized void add(Context c, String tag, String text, int level) {
        try {
            JSONArray arr = new JSONArray(sp(c).getString(KEY_EVENTS, "[]"));
            JSONObject o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("g", tag);
            o.put("x", text);
            o.put("l", level);
            JSONArray next = new JSONArray();
            next.put(o);
            for (int i = 0; i < arr.length() && next.length() < MAX_EVENTS; i++) {
                next.put(arr.get(i));
            }
            sp(c).edit().putString(KEY_EVENTS, next.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static synchronized List<Event> events(Context c) {
        List<Event> out = new ArrayList<Event>();
        try {
            JSONArray arr = new JSONArray(sp(c).getString(KEY_EVENTS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Event e = new Event();
                e.time = o.optLong("t");
                e.tag = o.optString("g");
                e.text = o.optString("x");
                e.level = o.optInt("l");
                out.add(e);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static synchronized String export(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("风雪防护 事件日志\n");
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
        for (Event e : events(c)) {
            sb.append(f.format(new Date(e.time))).append(" [").append(e.tag).append("] ")
                    .append(e.text).append('\n');
        }
        return sb.toString();
    }

    public static synchronized void clear(Context c) {
        sp(c).edit().putString(KEY_EVENTS, "[]").apply();
    }

    public static void incBlocked(Context c) {
        sp(c).edit().putInt(KEY_BLOCKED, sp(c).getInt(KEY_BLOCKED, 0) + 1).apply();
    }

    public static void incBlocked(Context c, int n) {
        sp(c).edit().putInt(KEY_BLOCKED, sp(c).getInt(KEY_BLOCKED, 0) + n).apply();
    }

    public static int blocked(Context c) {
        return sp(c).getInt(KEY_BLOCKED, 0);
    }

    public static void setScanned(Context c, int n) {
        sp(c).edit().putInt(KEY_SCANNED, n).apply();
    }

    public static int scanned(Context c) {
        return sp(c).getInt(KEY_SCANNED, 0);
    }

    private LogStore() {
    }
}