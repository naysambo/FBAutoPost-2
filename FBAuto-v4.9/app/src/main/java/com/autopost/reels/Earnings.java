package com.autopost.reels;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Earnings read from Facebook's Professional dashboard, and their daily history. */
public class Earnings {

    private static final String PREFS = "reels_earnings";

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- earnings ----------

    public static class Earning {
        public long time;
        public double value;
        public String text;   // as shown on Facebook, e.g. "$12.34"
        public String label;  // e.g. "Approximate earnings · Last 28 days"
    }

    /** Labels that sit next to the earnings amount, most specific first. */
    public static final String[] EARNING_LABELS = {
            "approximate earnings", "estimated earnings", "total earnings", "net earnings",
            "your earnings", "earnings", "ប្រាក់ចំណូលប្រហាក់ប្រហែល", "ប្រាក់ចំណូល"};

    private static final Pattern AMOUNT = Pattern.compile(
            "(?:US\\$|\\$|€|£|₹|៛|USD|KHR|EUR)\\s?\\d(?:[\\d.,]*\\d)?"
                    + "|\\d(?:[\\d.,]*\\d)?\\s?(?:US\\$|\\$|USD|KHR|៛|€)");
    private static final Pattern PERIOD = Pattern.compile(
            "(?i)(last \\d+ days|\\d+ days|this month|lifetime|[A-Z][a-z]{2} \\d{1,2}\\s?[-–]\\s?[A-Z]?[a-z]{0,2} ?\\d{1,2}.*)");

    /** Looks through the texts on a Facebook screen for an earnings amount. Returns null if none. */
    public static Earning findEarning(List<String> texts) {
        for (String label : EARNING_LABELS) {
            for (int i = 0; i < texts.size(); i++) {
                String t = texts.get(i);
                if (!t.toLowerCase(Locale.ROOT).contains(label)) continue;
                if (t.length() > 60) continue; // a heading, not a sentence inside someone's post
                for (int j = i; j < Math.min(texts.size(), i + 10); j++) {
                    Matcher m = AMOUNT.matcher(texts.get(j));
                    if (m.find()) {
                        Earning e = new Earning();
                        e.time = System.currentTimeMillis();
                        e.text = m.group().trim();
                        e.value = parseNumber(e.text);
                        String period = "";
                        for (int k = Math.max(0, i - 3); k < Math.min(texts.size(), i + 12); k++) {
                            Matcher pm = PERIOD.matcher(texts.get(k));
                            if (pm.find() && texts.get(k).length() < 40) {
                                period = texts.get(k).trim();
                                break;
                            }
                        }
                        String nice = label.substring(0, 1).toUpperCase(Locale.ROOT) + label.substring(1);
                        e.label = period.isEmpty() ? nice : nice + " · " + period;
                        return e;
                    }
                }
            }
        }
        return null;
    }

    /** True if the screen looks like Facebook's dashboard / monetization pages. */
    public static boolean looksLikeDashboard(List<String> texts) {
        String[] ctx = {"dashboard", "monetization", "monetisation", "payout",
                "qualified views", "earnings rate", "ផ្ទាំងគ្រប់គ្រង", "ការរកប្រាក់"};
        for (String t : texts) {
            String l = t.toLowerCase(Locale.ROOT);
            if (l.length() > 60) continue;
            for (String c : ctx) if (l.contains(c)) return true;
        }
        return false;
    }

    private static double parseNumber(String s) {
        String digits = s.replaceAll("[^0-9.,]", "");
        // "1,234.56" → 1234.56 ; "1.234,56" → 1234.56
        if (digits.contains(",") && digits.contains(".")) {
            if (digits.lastIndexOf(',') > digits.lastIndexOf('.')) digits = digits.replace(".", "").replace(',', '.');
            else digits = digits.replace(",", "");
        } else if (digits.contains(",")) {
            int after = digits.length() - digits.lastIndexOf(',') - 1;
            digits = after == 2 ? digits.replace(',', '.') : digits.replace(",", "");
        }
        try {
            return Double.parseDouble(digits);
        } catch (Exception e) {
            return 0;
        }
    }

    /** Saves a reading. Keeps the latest reading per day, up to 120 days. Returns true if it changed. */
    public static synchronized boolean saveEarning(Context c, Earning e) {
        Earning last = lastEarning(c);
        boolean changed = last == null || !last.text.equals(e.text) || !last.label.equals(e.label);
        try {
            JSONArray a = new JSONArray(prefs(c).getString("earnings", "[]"));
            String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(e.time));
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(o.getLong("t")));
                if (!d.equals(day)) out.put(o);
            }
            JSONObject o = new JSONObject();
            o.put("t", e.time);
            o.put("v", e.value);
            o.put("s", e.text);
            o.put("l", e.label);
            out.put(o);
            while (out.length() > 120) out.remove(0);
            prefs(c).edit().putString("earnings", out.toString()).apply();
        } catch (Exception ignored) {
        }
        return changed;
    }

    public static List<Earning> earnings(Context c) {
        List<Earning> list = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("earnings", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Earning e = new Earning();
                e.time = o.getLong("t");
                e.value = o.optDouble("v", 0);
                e.text = o.optString("s");
                e.label = o.optString("l");
                list.add(e);
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static Earning lastEarning(Context c) {
        List<Earning> l = earnings(c);
        return l.isEmpty() ? null : l.get(l.size() - 1);
    }

    // ---------- earnings settings ----------

    public static final String DEFAULT_LINK = "https://www.facebook.com/professional_dashboard/";

    public static String earningsLink(Context c) {
        return prefs(c).getString("earnLink", DEFAULT_LINK);
    }

    public static void setEarningsLink(Context c, String link) {
        prefs(c).edit().putString("earnLink", link.trim()).apply();
    }

    public static long lastEarningCheck(Context c) {
        return prefs(c).getLong("lastCheck", 0);
    }

    public static void setLastEarningCheck(Context c) {
        prefs(c).edit().putLong("lastCheck", System.currentTimeMillis()).apply();
    }

    /** Test helper. */
    public static void clear(Context c) {
        prefs(c).edit().clear().commit();
    }
}
