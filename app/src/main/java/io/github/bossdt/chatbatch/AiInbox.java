package io.github.bossdt.chatbatch;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

final class AiInbox {
    private static final Uri BRIDGE = Uri.parse("content://" + AiBridge.AUTHORITY);
    private static Candidate pending;

    private final Activity activity;
    private final ChatLayout layout;
    private final Supplier<ViewGroup> currentList;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable poll = this::poll;

    private Map<String, Entry> previous = new HashMap<>();
    private ViewGroup previousList;
    private long cooldown;
    private boolean closed;
    private Boolean bridgeAvailable;

    AiInbox(Activity activity, ChatLayout layout, Supplier<ViewGroup> currentList) {
        this.activity = activity;
        this.layout = layout;
        this.currentList = currentList;
        main.postDelayed(poll, 500);
    }

    void close() {
        closed = true;
        previous.clear();
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
    }

    static Candidate takeCandidate(Activity room) {
        Candidate next = pending;
        pending = null;
        return next != null && next.sourceTask == room.getTaskId()
                && next.expiresAt >= SystemClock.uptimeMillis() ? next : null;
    }

    static void discardCandidate() {
        pending = null;
    }

    private void poll() {
        if (closed) return;
        if (currentList.get() == null) {
            previous.clear();
            previousList = null;
            schedule();
            return;
        }
        worker.execute(() -> {
            boolean allowed = allAllowed();
            main.post(() -> {
                if (closed) return;
                try {
                    if (allowed) inspect();
                    else {
                        previous.clear();
                        previousList = null;
                    }
                } finally {
                    schedule();
                }
            });
        });
    }

    private boolean allAllowed() {
        try {
            Bundle result = activity.getContentResolver().call(
                    BRIDGE, AiBridge.METHOD_INBOX_STATUS, null, null);
            reportBridge(result != null);
            return result != null && result.getBoolean(AiBridge.RESULT_ALL_ALLOWED);
        } catch (RuntimeException unavailable) {
            reportBridge(false);
            return false;
        }
    }

    private void reportBridge(boolean connected) {
        if (Boolean.valueOf(connected).equals(bridgeAvailable)) return;
        bridgeAvailable = connected;
        Log.i(ChatBatchModule.TAG, connected ? "Inbox AI service reachable"
                : "Inbox AI service unavailable");
    }

    private void schedule() {
        if (!closed) main.postDelayed(poll, 900);
    }

    private void inspect() {
        ViewGroup list = currentList.get();
        if (list == null || layout.isUpdating(list)) return;
        if (previousList != list) {
            previous.clear();
            previousList = list;
        }
        Map<String, Entry> current = new HashMap<>();
        Set<String> repeated = new HashSet<>();
        for (int i = 0; i < list.getChildCount(); i++) {
            View view = list.getChildAt(i);
            ChatLayout.Row row = ChatLayout.describe(view);
            if (row == null || !view.isEnabled() || !view.isClickable()
                    || layout.position(list, view) < 0 || row.detail.trim().isEmpty()) continue;
            String name = row.name.trim();
            if (current.containsKey(name)) repeated.add(name);
            current.put(name, new Entry(row, view));
        }
        for (String name : repeated) current.remove(name);
        Entry changed = null;
        for (Entry entry : current.values()) {
            Entry prior = previous.get(entry.row.name.trim());
            if (prior != null && prior.row.detail.equals(entry.row.detail) && entry.newIncoming(prior)) {
                if (changed == null
                        || layout.position(list, entry.view) < layout.position(list, changed.view)) {
                    changed = entry;
                }
            }
        }
        previous = current;
        long now = SystemClock.uptimeMillis();
        if (changed == null || now < cooldown || currentList.get() != list) return;
        pending = new Candidate(changed.row.name.trim(), changed.row.preview.trim(),
                activity.getTaskId(), now + 3000);
        cooldown = now + 3000;
        if (!changed.view.performClick()) pending = null;
    }

    private static final class Entry {
        final ChatLayout.Row row;
        final View view;
        final int unread;
        final boolean outgoing;

        Entry(ChatLayout.Row row, View view) {
            this.row = row;
            this.view = view;
            View badge = ChatLayout.byName(view, "badge_view");
            unread = badge == null ? 0 : unreadNumber(badge);
            outgoing = ChatLayout.shown(ChatLayout.byName(view, "iv_msg_status"));
        }

        boolean newIncoming(Entry prior) {
            return unread > 0 && unread >= prior.unread && !outgoing
                    && !row.preview.equals(prior.row.preview) && !row.preview.trim().isEmpty()
                    && row.preview.length() <= 3000;
        }

        private static int unreadNumber(View view) {
            if (!ChatLayout.shown(view)) return 0;
            if (view instanceof android.widget.TextView) {
                String label = ((android.widget.TextView) view).getText().toString().trim();
                if (label.matches("[1-9][0-9]{0,2}\\+?")) {
                    return Integer.parseInt(label.replace("+", ""));
                }
            }
            if (!(view instanceof ViewGroup)) return 0;
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                int count = unreadNumber(group.getChildAt(i));
                if (count != 0) return count;
            }
            return 0;
        }
    }

    static final class Candidate {
        final String name;
        final String preview;
        final int sourceTask;
        final long expiresAt;

        Candidate(String name, String preview, int sourceTask, long expiresAt) {
            this.name = name;
            this.preview = preview;
            this.sourceTask = sourceTask;
            this.expiresAt = expiresAt;
        }
    }
}
