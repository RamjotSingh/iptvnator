package org.tvshell.iptvnator.backend;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The shell's recent provider events, which the TV app shows in Settings › Diagnostics
 * ({@code GET /api/log}). Entries name routes, API actions, sizes and failure codes; they never
 * hold provider addresses, accounts or tokens. Mirrors apps/tv-webos-service/src/service-log.ts.
 */
public final class ServiceLog {
    static final int LIMIT = 300;
    private static final Pattern API_NAME = Pattern.compile("[A-Za-z0-9_]{1,40}");
    private static final Pattern FAILURE_CODE = Pattern.compile("[A-Z][A-Z0-9_]{1,39}");

    private static final class Entry {
        final long at;
        final String level;
        final String text;

        Entry(long at, String level, String text) {
            this.at = at;
            this.level = level;
            this.text = text;
        }
    }

    private final ArrayDeque<Entry> entries = new ArrayDeque<Entry>();

    public void info(String text) {
        add("info", text);
    }

    public void warn(String text) {
        add("warn", text);
    }

    public void error(String text) {
        add("error", text);
    }

    private synchronized void add(String level, String text) {
        entries.addLast(new Entry(System.currentTimeMillis(), level, text));
        if (entries.size() > LIMIT) entries.removeFirst();
    }

    /** {@code {entries: [{at, level, text}]}}, oldest first. */
    synchronized Map<String, Object> toJson() {
        List<Object> list = Json.array();
        for (Entry entry : entries) {
            Map<String, Object> item = Json.object();
            item.put("at", Long.valueOf(entry.at));
            item.put("level", entry.level);
            item.put("text", entry.text);
            list.add(item);
        }
        Map<String, Object> out = Json.object();
        out.put("entries", list);
        return out;
    }

    static String megabytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }

    public static String memoryUse() {
        Runtime runtime = Runtime.getRuntime();
        return "heap " + megabytes(runtime.totalMemory() - runtime.freeMemory()) + " of " + megabytes(runtime.maxMemory());
    }

    /** Only API names are kept, never parameter values. */
    private static String apiName(String value) {
        return value != null && API_NAME.matcher(value).matches() ? value : "";
    }

    /** {@code xtream get_vod_streams}, {@code stalker vod/get_ordered_list} or {@code parse playlist}. */
    static String requestName(String route, Map<String, String> query) {
        if (route.equals("parse")) return "parse playlist";
        String action = apiName(query.get("action"));
        if (route.equals("xtream")) return "xtream " + (action.isEmpty() ? "account" : action);
        String type = apiName(query.get("type"));
        String what = type.isEmpty() ? action : action.isEmpty() ? type : type + "/" + action;
        return route + " " + (what.isEmpty() ? "request" : what);
    }

    /** A gateway failure code, or {@code fallback}. */
    static String failureName(Object code, String fallback) {
        return code instanceof String && FAILURE_CODE.matcher((String) code).matches() ? (String) code : fallback;
    }

    Request request(String name) {
        return new Request(name);
    }

    /** One provider request from its start; each outcome writes one line. */
    final class Request {
        private final String name;
        private final long started = System.nanoTime();

        Request(String name) {
            this.name = name;
        }

        private String elapsed() {
            return String.format(Locale.ROOT, "%.1f s", (System.nanoTime() - started) / 1e9);
        }

        void relayed(long bytes) {
            info(name + ": relayed " + megabytes(bytes) + " in " + elapsed() + " \u00b7 " + memoryUse());
        }

        /** A playlist converted into the document the app reads. */
        void converted(long bytes) {
            info(name + ": answered with " + megabytes(bytes) + " in " + elapsed() + " \u00b7 " + memoryUse());
        }

        /** A playlist converted while it arrived. */
        void converted(int items, long bytes) {
            info(name + ": converted " + items + " entries into " + megabytes(bytes) + " in " + elapsed() + " \u00b7 "
                + memoryUse());
        }

        void cutForSize(long bytes) {
            warn(name + ": cut short at this service\u2019s size limit after " + megabytes(bytes) + ", " + elapsed()
                + " \u00b7 " + memoryUse());
        }

        void stopped(long bytes, String reason) {
            warn(name + ": the provider stopped after " + megabytes(bytes) + ", " + elapsed() + " (" + reason + ") \u00b7 "
                + memoryUse());
        }

        void left(long bytes) {
            info(name + ": the app left after " + megabytes(bytes) + ", " + elapsed());
        }

        /** An answer that is not relayed: a failure body, or a provider reply that is not a JSON list. */
        void answered(int status, Map<String, Object> body) {
            Object failureStatus = body.get("status");
            boolean failed = status >= 400
                || (failureStatus instanceof Number && body.get("message") instanceof String && !body.containsKey("payload"));
            if (!failed) {
                info(name + ": answered in " + elapsed() + " with a reply that is not a JSON list");
                return;
            }
            String code = failureName(body.get("code"), "");
            warn(name + ": failed after " + elapsed() + " (HTTP " + (failureStatus instanceof Number ? failureStatus : status)
                + (code.isEmpty() ? "" : ", " + code) + ")");
        }
    }
}
