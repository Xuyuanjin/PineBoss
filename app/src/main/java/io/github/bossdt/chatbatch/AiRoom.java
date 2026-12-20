package io.github.bossdt.chatbatch;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AiRoom {
    private static final Uri BRIDGE = Uri.parse("content://" + AiBridge.AUTHORITY);
    private static final long POLL_MS = 700;
    private static final long AFTER_DIALOG_MS = 260;

    private final Activity activity;
    private final ChatLayout layout;
    private final FrameLayout content;
    private final TextView button;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ViewTreeObserver.OnGlobalLayoutListener globalLayout = this::onLayout;
    private final ViewTreeObserver.OnScrollChangedListener scrollHistory = this::observeHistory;
    private final Runnable poll = this::poll;
    private final int[] location = new int[2];
    private final int[] bubbleLocation = new int[2];
    private final int[] avatarLocation = new int[2];
    private final TreeMap<Integer, Message> history = new TreeMap<>();
    private ViewGroup historyList;
    private Object historyAdapter;
    private String historyTitle;

    private AlertDialog dialog;
    private boolean closed;
    private boolean automatic;
    private boolean requesting;
    private int requestVersion;
    private Message observed;
    private SendPending pendingSend;
    private AiInbox.Candidate inboxCandidate;

    AiRoom(Activity activity, ChatLayout layout) {
        this.activity = activity;
        this.layout = layout;
        content = activity.findViewById(android.R.id.content);
        button = BossUi.action(activity, "AI 坐席");
        button.setOnClickListener(ignored -> showMenu());
        button.setVisibility(View.GONE);
        FrameLayout.LayoutParams placement = new FrameLayout.LayoutParams(
                dp(72), dp(BossUi.ACTION_HEIGHT), Gravity.TOP | Gravity.LEFT);
        content.addView(button, placement);
        content.getViewTreeObserver().addOnGlobalLayoutListener(globalLayout);
        content.getViewTreeObserver().addOnScrollChangedListener(scrollHistory);
        onLayout();
    }

    void close() {
        if (closed) return;
        closed = true;
        requestVersion++;
        automatic = false;
        observed = null;
        pendingSend = null;
        inboxCandidate = null;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        if (dialog != null) dialog.dismiss();
        ViewTreeObserver observer = content.getViewTreeObserver();
        if (observer.isAlive()) {
            observer.removeOnGlobalLayoutListener(globalLayout);
            observer.removeOnScrollChangedListener(scrollHistory);
        }
        clearHistory();
        content.removeView(button);
    }

    private void onLayout() {
        if (closed) return;
        try {
            View header = ChatLayout.byName(content, "title_view");
            View nativeMenu = header == null ? null : ChatLayout.byName(header, "iv_action_2");
            if (!ChatLayout.shown(nativeMenu) || composer() == null) {
                if (button.getVisibility() != View.GONE) button.setVisibility(View.GONE);
                return;
            }
            content.getLocationInWindow(location);
            int left = location[0];
            int top = location[1];
            nativeMenu.getLocationInWindow(location);
            float x = location[0] - left - dp(74);
            float y = location[1] - top + (nativeMenu.getHeight() - dp(BossUi.ACTION_HEIGHT)) / 2f;
            if (x < dp(45) || y < 0) {
                if (button.getVisibility() != View.GONE) button.setVisibility(View.GONE);
                return;
            }
            if (button.getTranslationX() != x) button.setTranslationX(x);
            if (button.getTranslationY() != y) button.setTranslationY(y);
            if (button.getVisibility() != View.VISIBLE) button.setVisibility(View.VISIBLE);
            observeHistory();
        } catch (RuntimeException ignored) {
            if (button.getVisibility() != View.GONE) button.setVisibility(View.GONE);
        }
    }

    private void showMenu() {
        if (!active()) return;
        inboxCandidate = null;
        String mode = automatic ? "关闭本会话自动回复" : "开启本会话自动回复";
        show(new AlertDialog.Builder(activity).setTitle("AI 坐席")
                .setItems(new String[]{"生成回复草稿", mode, "厂商和提示词设置"}, (window, which) -> {
                    switch (which) {
                        case 0:
                            afterDialog(this::generateDraft);
                            break;
                        case 1:
                            if (automatic) {
                                disableAutomatic();
                                toast("自动回复已关闭");
                            } else {
                                confirmAutomatic();
                            }
                            break;
                        case 2:
                            BossUi.openAiSettings(activity);
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton("关闭", null)
                .create());
    }

    private void confirmAutomatic() {
        show(new AlertDialog.Builder(activity).setTitle("开启本会话自动回复")
                .setMessage("开启后，当前会话收到的新文字消息会发给已配置的 AI 厂商。"
                        + "坐席会自动发送生成的回复，离开聊天页即停止。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开启", (window, which) -> afterDialog(this::enableAutomatic))
                .create());
    }

    private void show(AlertDialog next) {
        dialog = next;
        next.setOnDismissListener(ignored -> {
            if (dialog == next) dialog = null;
        });
        next.show();
    }

    private void afterDialog(Runnable action) {
        main.postDelayed(() -> {
            if (active()) runRoomAction(action);
        }, AFTER_DIALOG_MS);
    }

    private void runRoomAction(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ignored) {
            disableAutomatic();
            toast("会话布局已变化，请重新打开 AI 坐席");
        }
    }

    private void enableAutomatic() {
        if (closed || automatic) return;
        if (latestMessage() == null) {
            toast("请滑到会话底部再开启");
            return;
        }
        if (requesting) {
            toast("AI 坐席正在处理");
            return;
        }
        requesting = true;
        int version = ++requestVersion;
        worker.execute(() -> {
            String error = configurationError(true);
            main.post(() -> runRoomAction(() -> enableIfReady(version, error)));
        });
    }

    private void enableIfReady(int version, String error) {
        if (closed || requestVersion != version) return;
        requesting = false;
        if (!active()) return;
        if (error != null) {
            toast(error);
            return;
        }
        Message latest = latestMessage();
        if (latest == null) {
            toast("请滑到会话底部再开启");
            return;
        }
        observed = latest;
        automatic = true;
        button.setText("坐席已开");
        button.setContentDescription("AI 坐席，自动回复已开启");
        toast("已开启本会话自动回复");
        schedulePoll();
    }

    private void disableAutomatic() {
        automatic = false;
        observed = null;
        main.removeCallbacks(poll);
        if (pendingSend != null) pendingSend = null;
        button.setText("AI 坐席");
        button.setContentDescription(null);
    }

    private void generateDraft() {
        EditText composer = composer();
        if (composer == null || composer.length() != 0) {
            toast("请先清空输入框再生成草稿");
            return;
        }
        Message latest = latestMessage();
        if (latest == null || !latest.incoming || latest.text.isEmpty()) {
            toast("请滑到会话底部，等待对方的文字消息");
            return;
        }
        if (requesting || pendingSend != null) {
            toast("AI 坐席正在处理");
            return;
        }
        request(latest, false);
    }

    private void schedulePoll() {
        main.removeCallbacks(poll);
        if (automatic && !closed) main.postDelayed(poll, POLL_MS);
    }

    private void poll() {
        if (!automatic || closed) return;
        try {
            if (!active() || dialog != null || requesting || pendingSend != null) return;
            Message latest = latestMessage();
            if (latest == null) return;
            Message prior = observed;
            observed = latest;
            if (prior == null || !latest.sameRoom(prior)) {
                disableAutomatic();
                toast("会话已变化，自动回复已关闭");
                return;
            }
            if (latest.position <= prior.position || !latest.incoming || latest.text.isEmpty()) {
                return;
            }
            EditText composer = composer();
            if (composer == null || composer.length() != 0) return;
            Message anchor = messageAt(latest.list, latest.adapter, latest.title, prior.position);
            if (prior.matches(anchor)) request(latest, true);
        } catch (RuntimeException ignored) {
            disableAutomatic();
            toast("会话布局已变化，自动回复已关闭");
        } finally {
            schedulePoll();
        }
    }

    private void request(Message message, boolean send) {
        if (message.text.length() > AiProvider.MAX_TURN_CHARS) {
            toast("消息过长，无法生成回复");
            return;
        }
        requesting = true;
        int version = ++requestVersion;
        List<AiProvider.Turn> turns = previousTurns(message);
        if (!send) toast("正在生成回复…");
        worker.execute(() -> {
            Result result = requestReply(message.text, turns, send, false);
            main.post(() -> runRoomAction(() -> applyResult(version, message, send, result)));
        });
    }

    void replyFromInbox(AiInbox.Candidate candidate) {
        inboxCandidate = candidate;
        main.post(() -> findInboxMessage(candidate));
    }

    private void findInboxMessage(AiInbox.Candidate candidate) {
        if (closed || inboxCandidate != candidate) return;
        if (SystemClock.uptimeMillis() > candidate.expiresAt) {
            inboxCandidate = null;
            return;
        }
        Message latest = active() ? latestMessage() : null;
        EditText editor = latest == null ? null : composer();
        if (latest == null || editor == null) {
            main.postDelayed(() -> findInboxMessage(candidate), 100);
            return;
        }
        if (!latest.incoming || !latest.title.equals(candidate.name)
                || !latest.text.equals(candidate.preview) || editor.length() != 0) {
            main.postDelayed(() -> findInboxMessage(candidate), 100);
            return;
        }
        requesting = true;
        List<AiProvider.Turn> turns = previousTurns(latest);
        worker.execute(() -> {
            Result result = requestReply(latest.text, turns, true, true);
            main.post(() -> runRoomAction(() -> applyInboxReply(candidate, latest, result)));
        });
    }

    private void applyInboxReply(AiInbox.Candidate candidate, Message message, Result result) {
        requesting = false;
        if (closed || inboxCandidate != candidate) return;
        if (result.error != null) {
            inboxCandidate = null;
            toast(result.error);
            return;
        }
        EditText editor = active() ? composer() : null;
        if (editor == null || editor.length() != 0 || !editor.isEnabled()
                || !message.matches(latestMessage())) {
            inboxCandidate = null;
            return;
        }
        editor.setText(result.reply);
        editor.setSelection(editor.length());
        main.postDelayed(() -> runRoomAction(() -> sendInboxDraft(candidate, message, editor,
                result.reply)), 180);
    }

    private void sendInboxDraft(AiInbox.Candidate candidate, Message message, EditText editor,
            String reply) {
        if (inboxCandidate != candidate || !active() || composer() != editor
                || !reply.contentEquals(editor.getText()) || !message.matches(latestMessage())) {
            inboxCandidate = null;
            return;
        }
        inboxCandidate = null;
        View action = sendButton(editor);
        if (action == null || !action.performClick()) {
            toast("未找到发送按钮，回复草稿已保留");
            return;
        }
        waitForInboxReply(message, reply, SystemClock.uptimeMillis() + 4500);
    }

    private void waitForInboxReply(Message incoming, String reply, long deadline) {
        if (!active() || dialog != null) return;
        Message outgoing = latestMessage();
        if (incoming.sameRoom(outgoing) && outgoing.position > incoming.position
                && outgoing.direction == 1 && outgoing.text.equals(reply)) {
            activity.finish();
        } else if (SystemClock.uptimeMillis() < deadline) {
            main.postDelayed(() -> runRoomAction(() -> waitForInboxReply(incoming, reply, deadline)),
                    150);
        } else {
            toast("未确认自动回复结果，请查看当前会话");
        }
    }

    private Result requestReply(String input, List<AiProvider.Turn> history, boolean automatic,
            boolean all) {
        try {
            String configuration = configurationError(automatic, all);
            if (configuration != null) return Result.error(configuration);
            Bundle arguments = new Bundle();
            arguments.putString(AiBridge.EXTRA_INPUT, input);
            ArrayList<String> roles = new ArrayList<>(history.size());
            ArrayList<String> messages = new ArrayList<>(history.size());
            for (AiProvider.Turn turn : history) {
                roles.add(turn.role);
                messages.add(turn.text);
            }
            arguments.putStringArrayList(AiBridge.EXTRA_HISTORY_ROLES, roles);
            arguments.putStringArrayList(AiBridge.EXTRA_HISTORY_TEXTS, messages);
            arguments.putBoolean(AiBridge.EXTRA_AUTOMATIC, automatic);
            arguments.putBoolean(AiBridge.EXTRA_ALL, all);
            Bundle response = activity.getContentResolver().call(
                    BRIDGE, AiBridge.METHOD_REPLY, null, arguments);
            if (response == null) return Result.error("AI 服务暂不可用");
            String reply = response.getString(AiBridge.RESULT_REPLY);
            if (reply != null && !reply.trim().isEmpty()) {
                Log.i(ChatBatchModule.TAG, "AI reply received, prior turns=" + history.size());
                return Result.reply(reply.trim());
            }
            String error = response.getString(AiBridge.RESULT_ERROR);
            return Result.error(error == null ? "AI 服务未返回回复" : error);
        } catch (SecurityException denied) {
            return Result.error("BOSS 无权连接 PineBoss，检查 LSPosed 作用域后重开 BOSS");
        } catch (IllegalArgumentException unavailable) {
            return Result.error("找不到 PineBoss AI 服务，请确认新模块已安装");
        } catch (RuntimeException ignored) {
            return Result.error("PineBoss AI 服务暂不可用");
        }
    }

    private String configurationError(boolean automatic) {
        return configurationError(automatic, false);
    }

    private String configurationError(boolean automatic, boolean all) {
        try {
            Bundle state = activity.getContentResolver().call(
                    BRIDGE, AiBridge.METHOD_STATUS, null, null);
            if (state == null || !state.getBoolean(AiBridge.RESULT_READY)) {
                String reason = state == null ? null : state.getString(AiBridge.RESULT_ERROR);
                return reason == null ? "请先设置厂商、模型和 API Key" : reason;
            }
            if (all && !state.getBoolean(AiBridge.RESULT_ALL_ALLOWED)) {
                return "全部消息自动回复已关闭";
            }
            return automatic && !state.getBoolean(AiBridge.RESULT_AUTO_ALLOWED)
                    ? "请先在 AI 坐席设置中允许自动回复" : null;
        } catch (SecurityException denied) {
            return "BOSS 无权连接 PineBoss，检查 LSPosed 作用域后重开 BOSS";
        } catch (IllegalArgumentException unavailable) {
            return "找不到 PineBoss AI 服务，请确认新模块已安装";
        } catch (RuntimeException unavailable) {
            return "PineBoss AI 服务暂不可用";
        }
    }

    private void applyResult(int version, Message source, boolean send, Result result) {
        if (closed || requestVersion != version) return;
        requesting = false;
        if (!active() || (send && !automatic)) return;
        if (result.error != null) {
            if (send) disableAutomatic();
            toast(result.error);
            return;
        }
        if (!source.matches(latestMessage())) {
            if (!send) toast("收到新消息，请重新生成回复");
            return;
        }
        EditText composer = composer();
        if (composer == null || composer.length() != 0 || !composer.isEnabled()) {
            if (!send) toast("输入框已有内容，草稿未写入");
            return;
        }

        composer.setText(result.reply);
        composer.setSelection(composer.length());
        if (send && result.reply.contentEquals(composer.getText())) {
            pendingSend = new SendPending(source, composer, result.reply);
            main.postDelayed(() -> runRoomAction(this::sendDraft), 150);
        } else {
            toast("已生成回复草稿");
        }
    }

    private void sendDraft() {
        SendPending pending = pendingSend;
        pendingSend = null;
        if (pending == null || !automatic || !active()) return;
        if (composer() != pending.composer || !pending.text.contentEquals(pending.composer.getText())
                || !pending.message.matches(latestMessage())) {
            disableAutomatic();
            toast("会话或草稿已变化，自动回复已关闭");
            return;
        }
        View send = sendButton(pending.composer);
        if (send == null || !send.performClick()) {
            disableAutomatic();
            toast("未找到发送按钮，回复草稿已保留");
        }
    }

    private View sendButton(EditText editor) {
        View scope = ChatLayout.byName(content, "chat_functions");
        if (!ChatLayout.shown(scope) || !hasParent(editor, scope)) return null;
        Set<View> actions = new LinkedHashSet<>();
        findSendActions(scope, scope, editor, actions);
        return actions.size() == 1 ? actions.iterator().next() : null;
    }

    private static void findSendActions(View root, View view, EditText editor, Set<View> actions) {
        if (view == editor || !ChatLayout.shown(view)) return;
        CharSequence label = view instanceof TextView ? ((TextView) view).getText() : null;
        if (textIsSend(label) || textIsSend(view.getContentDescription())) {
            View action = ChatLayout.clickableAncestor(view, root);
            if (action != null && !hasParent(editor, action)) actions.add(action);
        }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            findSendActions(root, group.getChildAt(i), editor, actions);
        }
    }

    private static boolean textIsSend(CharSequence label) {
        return label != null && "发送".contentEquals(label);
    }

    private static boolean hasParent(View child, View ancestor) {
        for (ViewParent parent = child.getParent(); parent instanceof View; parent = parent.getParent()) {
            if (parent == ancestor) return true;
        }
        return false;
    }

    private EditText composer() {
        View view = ChatLayout.byName(content, "editText_with_scrollbar");
        return view instanceof EditText && ChatLayout.shown(view) ? (EditText) view : null;
    }

    private Message latestMessage() {
        ViewGroup list = messageList();
        if (list == null || list.canScrollVertically(1) || layout.isUpdating(list)) return null;
        String title = roomTitle();
        if (title.isEmpty()) return null;
        Object adapter = layout.adapter(list);
        return messageAt(list, adapter, title, layout.count(adapter) - 1);
    }

    private ViewGroup messageList() {
        View view = ChatLayout.byName(content, "mRecycleView");
        return view instanceof ViewGroup && ChatLayout.shown(view) ? (ViewGroup) view : null;
    }

    private String roomTitle() {
        View header = ChatLayout.byName(content, "title_view");
        return header == null ? "" : ChatLayout.text(header, "tv_title").trim();
    }

    private Message messageAt(ViewGroup list, Object adapter, String title, int position) {
        if (position < 0) return null;
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            if (layout.position(list, row) != position || !ChatLayout.shown(row)) continue;
            return readMessage(list, adapter, title, position, row);
        }
        return null;
    }

    private Message readMessage(ViewGroup list, Object adapter, String title, int position,
            View row) {
        View text = ChatLayout.byName(row, "tv_content_text");
        View avatar = ChatLayout.byName(row, "iv_avatar");
        if (!(text instanceof TextView) || avatar == null || !text.isShown()
                || !avatar.isShown() || text.getWidth() == 0 || avatar.getWidth() == 0) {
            return new Message(list, adapter, title, position, 0, "");
        }
        text.getLocationInWindow(bubbleLocation);
        avatar.getLocationInWindow(avatarLocation);
        int bubble = bubbleLocation[0];
        int photo = avatarLocation[0];
        int direction = photo + avatar.getWidth() <= bubble ? -1
                : photo >= bubble + text.getWidth() ? 1 : 0;
        return new Message(list, adapter, title, position, direction,
                ((TextView) text).getText().toString().trim());
    }

    private void observeHistory() {
        if (closed || !activity.hasWindowFocus()) return;
        try {
            ViewGroup list = messageList();
            if (list == null || layout.isUpdating(list)) return;
            Object adapter = layout.adapter(list);
            String title = roomTitle();
            if (adapter != null && !title.isEmpty()) updateHistory(list, adapter, title);
        } catch (RuntimeException changedLayout) {
            clearHistory();
        }
    }

    private void clearHistory() {
        history.clear();
        historyList = null;
        historyAdapter = null;
        historyTitle = null;
    }

    private void updateHistory(ViewGroup list, Object adapter, String title) {
        if (list != historyList || adapter != historyAdapter || !title.equals(historyTitle)) {
            clearHistory();
            historyList = list;
            historyAdapter = adapter;
            historyTitle = title;
        }
        TreeMap<Integer, Message> visible = new TreeMap<>();
        boolean overlap = false;
        boolean changed = false;
        int count = layout.count(adapter);
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            int position = layout.position(list, row);
            if (position < 0 || position >= count || !ChatLayout.shown(row)) continue;
            Message message = readMessage(list, adapter, title, position, row);
            Message cached = history.get(position);
            if (cached != null && message.direction != 0 && !message.text.isEmpty()) {
                if (message.matches(cached)) overlap = true;
                else changed = true;
            }
            if (message.direction != 0 && !message.text.isEmpty()
                    && message.text.length() <= AiProvider.MAX_TURN_CHARS) {
                visible.put(position, message);
            }
        }
        if (visible.isEmpty()) return;
        if (changed || !overlap) history.clear();
        history.tailMap(count, true).clear();
        history.putAll(visible);
        while (history.size() > AiProvider.MAX_HISTORY_TURNS) history.pollFirstEntry();
    }

    private List<AiProvider.Turn> previousTurns(Message latest) {
        updateHistory(latest.list, latest.adapter, latest.title);
        List<AiProvider.Turn> turns = new ArrayList<>();
        int budget = AiProvider.MAX_HISTORY_CHARS - latest.text.length();
        for (Map.Entry<Integer, Message> entry : history.headMap(latest.position, false)
                .descendingMap().entrySet()) {
            Message prior = entry.getValue();
            if (prior.text.length() > budget || turns.size() >= AiProvider.MAX_HISTORY_TURNS - 1) break;
            turns.add(0, new AiProvider.Turn(prior.incoming ? "user" : "assistant", prior.text));
            budget -= prior.text.length();
        }
        return turns;
    }

    private boolean active() {
        return !closed && !activity.isFinishing() && activity.hasWindowFocus()
                && button.isAttachedToWindow();
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private void toast(String text) {
        if (!closed) Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }

    private static final class Message {
        final ViewGroup list;
        final Object adapter;
        final String title;
        final int position;
        final int direction;
        final boolean incoming;
        final String text;

        Message(ViewGroup list, Object adapter, String title, int position, int direction, String text) {
            this.list = list;
            this.adapter = adapter;
            this.title = title;
            this.position = position;
            this.direction = direction;
            this.incoming = direction < 0;
            this.text = text;
        }

        boolean sameRoom(Message other) {
            return other != null && list == other.list && adapter == other.adapter
                    && title.equals(other.title);
        }

        boolean matches(Message other) {
            return sameRoom(other) && position == other.position && direction == other.direction
                    && text.equals(other.text);
        }
    }

    private static final class SendPending {
        final Message message;
        final EditText composer;
        final String text;

        SendPending(Message message, EditText composer, String text) {
            this.message = message;
            this.composer = composer;
            this.text = text;
        }
    }

    private static final class Result {
        final String reply;
        final String error;

        private Result(String reply, String error) {
            this.reply = reply;
            this.error = error;
        }

        static Result reply(String text) {
            return new Result(text, null);
        }

        static Result error(String text) {
            return new Result(null, text);
        }
    }
}
