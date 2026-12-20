package io.github.bossdt.chatbatch;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

final class BossUi {
    private static final String MODULE_PACKAGE = "com.pine.fuckboss";
    static final int ACTION_HEIGHT = 48;

    private BossUi() {}

    static TextView action(Context context, CharSequence label) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(15);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine();
        view.setMinHeight(dp(context, ACTION_HEIGHT));
        view.setMinWidth(dp(context, 52));
        view.setPaddingRelative(dp(context, 10), 0, dp(context, 10), 0);
        boolean dark = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        view.setTextColor(dark ? Color.rgb(148, 229, 224) : Color.rgb(0, 106, 108));
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                dark ? new int[]{0xe5264847, 0xe51b3838}
                     : new int[]{0xeef4fdfc, 0xe4dcf4f1});
        drawable.setCornerRadius(dp(context, 12));
        drawable.setStroke(dp(context, 1), dark ? 0x4069b5b0 : 0x3572b9b2);
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(
                dark ? 0x4069b5b0 : 0x3372b9b2), drawable, null);
        view.setBackground(new InsetDrawable(ripple, 0, dp(context, 4), 0, dp(context, 4)));
        return view;
    }

    static void openAiSettings(Activity activity) {
        Intent intent = new Intent().setComponent(new ComponentName(
                MODULE_PACKAGE, "io.github.bossdt.chatbatch.AiSettings"));
        try {
            activity.startActivity(intent);
        } catch (RuntimeException error) {
            Toast.makeText(activity, "无法打开 AI 坐席设置", Toast.LENGTH_SHORT).show();
        }
    }

    static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
