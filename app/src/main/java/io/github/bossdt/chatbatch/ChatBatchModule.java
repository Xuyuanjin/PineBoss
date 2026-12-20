package io.github.bossdt.chatbatch;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.util.Log;
import android.view.View;
import android.widget.PopupWindow;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

public final class ChatBatchModule extends XposedModule {
    static final String TARGET = "com.hpbr.bosszhipin";
    static final String TAG = "BossChatBatch";
    private static final String MAIN = TARGET + ".module.main.activity.MainActivity";
    private static final String CHAT = TARGET + ".chat.single.activity.ChatRoomActivity";

    private String processName;
    private ChatScreen screen;
    private Activity roomActivity;
    private AiRoom room;
    private AiInbox inbox;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        if (TARGET.equals(processName)) {
            Log.i(TAG, "Module loaded");
            log(Log.INFO, TAG, "Module loaded in target process");
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!TARGET.equals(processName) || !TARGET.equals(param.getPackageName())) {
            return;
        }
        try {
            ChatLayout layout = new ChatLayout(param.getClassLoader());
            hook(Instrumentation.class.getMethod("callActivityOnResume", Activity.class))
                    .intercept(chain -> {
                Object result = chain.proceed();
                Activity activity = (Activity) chain.getArg(0);
                if (MAIN.equals(activity.getClass().getName())) {
                    open(activity, layout);
                } else if (CHAT.equals(activity.getClass().getName())) {
                    openRoom(activity, layout);
                } else {
                    AiInbox.discardCandidate();
                }
                return result;
            });
            hook(Instrumentation.class.getMethod("callActivityOnPause", Activity.class))
                    .intercept(chain -> {
                if (screen != null && screen.activity == chain.getArg(0)) {
                    closeInbox();
                    screen.close();
                    screen = null;
                }
                if (roomActivity == chain.getArg(0)) closeRoom();
                return chain.proceed();
            });

            Method atLocation = PopupWindow.class.getMethod(
                    "showAtLocation", View.class, int.class, int.class, int.class);
            Method dropDown = PopupWindow.class.getMethod(
                    "showAsDropDown", View.class, int.class, int.class, int.class);
            for (Method method : new Method[]{atLocation, dropDown}) {
                hook(method).intercept(chain -> {
                    Object result = chain.proceed();
                    if (screen != null) screen.onPopup((PopupWindow) chain.getThisObject());
                    return result;
                });
            }
            hook(Dialog.class.getMethod("show")).intercept(chain -> {
                Object result = chain.proceed();
                if (screen != null) screen.onDialog((Dialog) chain.getThisObject());
                return result;
            });
            log(Log.INFO, TAG, "Hooks ready");
            Log.i(TAG, "Hooks ready");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            log(Log.ERROR, TAG, "Unable to initialize", e);
            Log.e(TAG, "Unable to initialize", e);
        }
    }

    private void open(Activity activity, ChatLayout layout) {
        closeInbox();
        AiInbox.discardCandidate();
        if (screen != null) screen.close();
        try {
            screen = new ChatScreen(activity, layout);
            ChatScreen current = screen;
            inbox = new AiInbox(activity, layout, current::autoReplyList);
        } catch (RuntimeException e) {
            screen = null;
            log(Log.ERROR, TAG, "Unable to attach chat controls", e);
        }
    }

    private void openRoom(Activity activity, ChatLayout layout) {
        closeRoom();
        try {
            room = new AiRoom(activity, layout);
            roomActivity = activity;
            AiInbox.Candidate candidate = AiInbox.takeCandidate(activity);
            if (candidate != null) room.replyFromInbox(candidate);
        } catch (RuntimeException error) {
            log(Log.ERROR, TAG, "Unable to attach AI controls", error);
        }
    }

    private void closeRoom() {
        if (room != null) room.close();
        room = null;
        roomActivity = null;
    }

    private void closeInbox() {
        if (inbox != null) inbox.close();
        inbox = null;
    }
}
