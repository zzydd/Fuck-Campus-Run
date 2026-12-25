package cn.zzydd.app.fuck_campus_run;

import android.app.AlertDialog;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class PrivacyPolicy {
    private static final String AMAP_TITLE = "《高德地图开放平台隐私权政策》";
    private static final String AMAP_URL = "https://lbs.amap.com/home/privacy/";
    private static final String HMS_LOCATION_PRIVACY = "https://developer.huawei.com/consumer/cn/doc/hmscore-guides/sdk-privacy-0000001248124670";

    static AlertDialog agreement(MainActivity a, Runnable accept) {
        LinearLayout body = Ui.column(a);
        Ui.pad(body, 24, 10);
        body.addView(Ui.text(a, "数据与地图", 16, R.color.ink, true));
        Ui.gap(body, 5);
        SpannableStringBuilder privacy = new SpannableStringBuilder("轨迹与设置在本机处理和保存。启用谷歌或华为融合定位时，对应的设备服务会接收当前模拟坐标。开发者不接收您的轨迹。同意后，应用启动时会向 GitCode 或 GitHub 检查更新。");
        link(privacy, "隐私详情", a::showPrivacyPolicy);
        paragraph(a, body, privacy);
        Ui.gap(body, 7);
        SpannableStringBuilder maps = new SpannableStringBuilder("同意本协议即授权使用高德地图 SDK。SDK 会联网展示地图，可能处理地图区域、设备和网络信息。详见\n");
        link(maps, AMAP_TITLE, () -> a.openWebLink(AMAP_URL));
        paragraph(a, body, maps);

        Ui.gap(body, 12);
        Ui.rule(body);
        Ui.gap(body, 12);
        body.addView(Ui.text(a, "使用约定", 16, R.color.ink, true));
        Ui.gap(body, 5);
        paragraph(a, body, "使用者对自身使用行为及其后果依法承担相应责任。");
        Ui.gap(body, 6);
        paragraph(a, body, "未经授权，禁止逆向工程、修改、传播或二次分发本程序。禁止将本程序用于任何商业用途。");
        Ui.gap(body, 6);
        paragraph(a, body, "禁止擅自获取或使用程序内置密钥。构成犯罪的，依法追究刑事责任。");
        Ui.gap(body, 10);
        body.addView(Ui.text(a, "本协议由开发者 ZZYDD 依法负责解释。", 14, R.color.muted, false));

        AlertDialog.Builder dialog = new AlertDialog.Builder(a)
                .setTitle("用户协议与隐私政策")
                .setView(reader(a, body));
        if (accept == null) return dialog.setPositiveButton("关闭", null).show();
        return dialog.setCancelable(false).setNegativeButton("不同意并退出", (d, w) -> a.finishAndRemoveTask())
                .setPositiveButton("同意并继续", (d, w) -> accept.run()).show();
    }

    static AlertDialog details(MainActivity a) {
        SpannableStringBuilder text = new SpannableStringBuilder(a.getText(R.string.privacy_policy_body));
        text.append("\n\n").append(a.getText(R.string.privacy_updates));
        text.append("\n\n");
        link(text, AMAP_TITLE, () -> a.openWebLink(AMAP_URL));
        text.append("\n");
        link(text, "《华为定位服务 SDK 隐私声明》", () -> a.openWebLink(HMS_LOCATION_PRIVACY));
        LinearLayout body = Ui.column(a);
        Ui.pad(body, 24, 10);
        paragraph(a, body, text);
        return new AlertDialog.Builder(a).setTitle(a.getString(R.string.app_name) + "隐私政策")
                .setView(reader(a, body)).setPositiveButton("关闭", null).show();
    }

    private static void paragraph(MainActivity a, LinearLayout body, CharSequence text) {
        TextView message = Ui.text(a, "", 15, R.color.ink, false);
        message.setText(text);
        message.setLineSpacing(a.dp(2), 1f);
        if (text instanceof Spanned) {
            message.setLinkTextColor(a.getColor(R.color.accent));
            message.setMovementMethod(LinkMovementMethod.getInstance());
        }
        body.addView(message);
    }

    private static ScrollView reader(MainActivity a, View body) {
        ScrollView scroll = new ScrollView(a) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int maxHeight = Math.min(a.dp(340), a.getWindowManager().getCurrentWindowMetrics().getBounds().height() / 2);
                if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED)
                    maxHeight = Math.min(maxHeight, MeasureSpec.getSize(heightSpec));
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(body);
        return scroll;
    }

    private static void link(SpannableStringBuilder text, String label, Runnable click) {
        int start = text.length();
        text.append(label);
        text.setSpan(new ClickableSpan() {
            @Override public void onClick(View view) { click.run(); }
        }, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

}
