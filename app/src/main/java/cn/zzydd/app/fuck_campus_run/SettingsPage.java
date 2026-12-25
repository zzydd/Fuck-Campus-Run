package cn.zzydd.app.fuck_campus_run;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import static cn.zzydd.app.fuck_campus_run.RunApp.NumberOption.*;

final class SettingsPage {
    private final MainActivity a;
    private final RunApp app;
    SettingsPage(MainActivity activity) { a = activity; app = a.app; }

    View show() {
        a.heading("设置");
        a.body.setFocusableInTouchMode(true);
        LinearLayout settings = Ui.card(a, R.color.surface);
        settings.addView(Ui.text(a, "模拟设置", 20, R.color.ink, true)); Ui.gap(settings, 6);
        option(settings, "目标配速", Track.clock(app.pace()) + " /km", this::editPace);
        Ui.rule(settings);
        List<Integer> rates = List.of(0, 1, 2, 5, 10);
        String[] labels = rates.stream().map(hz -> hz == 0 ? "默认" : hz + "Hz").toArray(String[]::new);
        int rate = rates.indexOf(app.publishHz());
        option(settings, "发布频率", labels[rate], a.canRecalculate() ? () ->
                pick("发布频率", labels, rate, i ->
                        app.preferences.edit().putInt(RunApp.PUBLISH_HZ, rates.get(i)).apply()) : null);
        variation(settings, "速度变化", RunApp.VARY_SPEED, SEGMENT, RIPPLE, SPEED_LIMIT);
        variation(settings, "位置噪声", RunApp.POSITION_NOISE, RunApp.NumberOption.NOISE);
        variation(settings, "路径变形", RunApp.DEFORM_PATH, RunApp.NumberOption.DEFORMATION);
        variation(settings, "起点飘移", RunApp.START_DRIFT, RunApp.NumberOption.START_DIAMETER);
        variation(settings, "终点飘移", RunApp.END_DRIFT, RunApp.NumberOption.END_DIAMETER, RunApp.NumberOption.END_ANGLE);
        boolean normalMode = !app.rootMode();
        if (normalMode) {
            LinearLayout normalRadio = radioOptions(false);
            Ui.rule(normalRadio);
            Switch google = addSwitch(normalRadio, "谷歌融合定位模型", app.googleFused());
            google.setEnabled(app.canChangeRootMode());
            google.setOnCheckedChangeListener((v, enabled) -> {
                if (enabled && !app.googleReplay.available()) {
                    v.setChecked(false);
                    a.toast("Google Play 服务不可用");
                    return;
                }
                app.preferences.edit().putBoolean(RunApp.GOOGLE_FUSED, enabled).apply();
            });
            if (app.huaweiReplay.available()) {
                Ui.rule(normalRadio);
                Switch huawei = addSwitch(normalRadio, "华为融合定位模型", app.huaweiFused());
                huawei.setEnabled(app.canChangeRootMode());
                huawei.setOnCheckedChangeListener((v, enabled) ->
                        app.preferences.edit().putBoolean(RunApp.HUAWEI_FUSED, enabled).apply());
            }
            settings.addView(normalRadio);
        }
        parameters(settings, "GPS 定位精度", ACCURACY, ACCURACY_JITTER);
        if (normalMode) {
            parameters(settings, "GPS 卫星附加信息", VISIBLE, USED, SAT_JITTER, CN0_MIN, CN0_MAX);
            parameters(settings, "步频与朝向预览", CADENCE, CADENCE_JITTER, YAW_LIMIT, YAW_INTERVAL);
        }
        a.body.addView(settings); Ui.gap(a.body, 15);

        LinearLayout theme = Ui.card(a, R.color.surface);
        theme.addView(Ui.text(a, "主题设置", 20, R.color.ink, true));
        Ui.gap(theme, 6);
        String[] appearance = {"系统", "浅色", "深色"};
        option(theme, "外观模式", appearance[app.appearance()], () ->
                pick("外观模式", appearance, app.appearance(), app::setAppearance));
        a.body.addView(theme); Ui.gap(a.body, 15);

        LinearLayout permissionCard = permissions();
        Ui.gap(a.body, 15);
        rootOptions();
        Ui.gap(a.body, 15);
        LinearLayout about = Ui.card(a, R.color.surface);
        Ui.pad(about, 18, 0);
        option(about, "作者个人主页", "查看", a::openAuthorProfile);
        Ui.rule(about);
        option(about, "检查更新", app.updates.checkLabel(), app.updates::checkManually).setTag(app.updates);
        Ui.rule(about);
        option(about, "程序发布页面", "查看", () -> a.openWebLink(UpdateClient.RELEASES));
        Ui.rule(about);
        option(about, "用户协议与隐私政策", "查看", a::showAgreement);
        Ui.rule(about);
        option(about, "当前程序版本", "v" + BuildConfig.VERSION_NAME, null);
        a.body.addView(about);
        return permissionCard;
    }

    private LinearLayout permissions() {
        LinearLayout permissions = Ui.card(a, R.color.surface);
        permissions.addView(Ui.text(a, "权限设置", 20, R.color.ink, true));
        for (Access access : new Access[]{Access.DEVICE, Access.LOCATION, Access.MOCK, Access.BATTERY,
                Access.INSTALL, Access.OVERLAY, Access.NOTICE}) {
            Ui.gap(permissions, 3);
            permission(permissions, access);
            if (access != Access.NOTICE) Ui.rule(permissions);
        }
        a.body.addView(permissions);
        return permissions;
    }

    private void variation(LinearLayout parent, String title, String key, RunApp.NumberOption... options) {
        Ui.rule(parent);
        Switch toggle = addSwitch(parent, title, app.enabled(key));
        LinearLayout fields = Ui.column(a);
        for (RunApp.NumberOption option : options) fields.addView(numberInput(option));
        parent.addView(fields);
        fields.setVisibility(toggle.isChecked() ? View.VISIBLE : View.GONE);
        toggle.setOnCheckedChangeListener((v, checked) -> {
            app.preferences.edit().putBoolean(key, checked).apply();
            fields.setVisibility(checked ? View.VISIBLE : View.GONE);
        });
    }

    private Switch addSwitch(LinearLayout parent, String title, boolean checked) {
        Switch toggle = new Switch(a);
        toggle.setText(title);
        toggle.setTextSize(16);
        toggle.setTextColor(a.getColor(R.color.ink));
        toggle.setMinHeight(a.dp(52));
        toggle.setChecked(checked);
        parent.addView(toggle);
        return toggle;
    }

    private LinearLayout radioOptions(boolean root) {
        LinearLayout group = Ui.column(a);
        for (RunApp.RadioSource source : RunApp.RadioSource.values()) {
            Ui.rule(group);
            Switch toggle = addSwitch(group, source.title, app.radioEnabled(source, root));
            toggle.setOnCheckedChangeListener((v, checked) ->
                    app.preferences.edit().putBoolean(source.key(root), checked).apply());
        }
        return group;
    }

    private void rootOptions() {
        LinearLayout card = Ui.card(a, R.color.surface);
        card.addView(Ui.text(a, "Root选项", 20, R.color.ink, true));
        Ui.gap(card, 6);
        Switch mode = addSwitch(card, app.checkingRoot ? "正在检测 Root 权限…" : "Root 模式", app.rootMode());
        boolean editable = app.canChangeRootMode() && !app.checkingRoot;
        mode.setEnabled(editable);
        LinearLayout options = Ui.column(a);
        Ui.rule(options);
        option(options, "Root 权限", "检测", () -> app.checkRootAccess(false));
        Ui.rule(options);
        option(options, "框架设置", "打开", a::openFrameworkScope);
        Ui.rule(options);
        Switch apps = addSwitch(options, "应用层模拟", app.appLayer());
        Ui.rule(options);
        Switch system = addSwitch(options, "系统层模拟", app.systemLayer());
        apps.setEnabled(editable);
        system.setEnabled(editable);
        apps.setOnCheckedChangeListener((v, enabled) ->
                app.preferences.edit().putBoolean(RunApp.APP_LAYER, enabled).apply());
        system.setOnCheckedChangeListener((v, enabled) ->
                app.preferences.edit().putBoolean(RunApp.SYSTEM_LAYER, enabled).apply());
        options.addView(radioOptions(true));
        parameters(options, "WiFi 与基站数量", WIFI_COUNT, WIFI_JITTER, CELL_COUNT, CELL_JITTER);
        parameters(options, "卫星与信号强度", VISIBLE, USED, SAT_JITTER, CN0_MIN, CN0_MAX);
        parameters(options, "步频与设备朝向", CADENCE, CADENCE_JITTER, YAW_LIMIT, YAW_INTERVAL);
        options.setVisibility(mode.isChecked() ? View.VISIBLE : View.GONE);
        card.addView(options);
        mode.setOnCheckedChangeListener((v, checked) -> {
            if (checked) {
                // 授权结果返回前，开关和回放使用的模式均保持关闭。
                v.setChecked(false);
                app.checkRootAccess(true);
                return;
            }
            app.preferences.edit().putBoolean(RunApp.ROOT_MODE, false).apply();
            a.render();
        });
        a.body.addView(card);
    }

    private String displayValue(RunApp.NumberOption option) {
        float value = app.value(option);
        return value == (int) value ? Integer.toString((int) value) : Float.toString(value);
    }

    private void parameters(LinearLayout parent, String title, RunApp.NumberOption... options) {
        Ui.rule(parent);
        option(parent, title, "调整", () -> {
            ScrollView scroll = new ScrollView(a);
            LinearLayout fields = Ui.column(a);
            Ui.pad(fields, 20, 8);
            scroll.addView(fields);
            EnumMap<RunApp.NumberOption, RangeInput> inputs = new EnumMap<>(RunApp.NumberOption.class);
            for (RunApp.NumberOption item : options) {
                RangeInput input = inputFor(item);
                inputs.put(item, input);
                fields.addView(numberRow(item, input));
            }
            AlertDialog dialog = new AlertDialog.Builder(a).setTitle(title).setView(scroll)
                    .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                var edit = app.preferences.edit();
                for (RunApp.NumberOption item : options) {
                    RangeInput input = inputs.get(item);
                    float value = readValue(input);
                    if (!(value >= item.min && value <= item.max) || (item.integer && value != (int) value)) {
                        input.requestFocus();
                        input.setOutOfRange(true);
                        return;
                    }
                    edit.putFloat(item.key, value);
                }
                if (inputs.containsKey(USED) && readValue(inputs.get(USED)) > readValue(inputs.get(VISIBLE))) {
                    Toast.makeText(a, "参与定位的卫星数不能超过可见卫星数", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (inputs.containsKey(CN0_MIN) && readValue(inputs.get(CN0_MIN)) > readValue(inputs.get(CN0_MAX))) {
                    Toast.makeText(a, "载噪比下限不能大于上限", Toast.LENGTH_SHORT).show();
                    return;
                }
                edit.apply();
                dialog.dismiss();
            });
        });
    }

    private static float readValue(RangeInput input) {
        try {
            return Float.parseFloat(input.getText().toString().replace(',', '.'));
        } catch (NumberFormatException e) { return Float.NaN; }
    }

    private LinearLayout numberRow(RunApp.NumberOption option, RangeInput input) {
        LinearLayout row = Ui.row(a);
        Ui.pad(row, 0, 4);
        TextView label = Ui.text(a, option.title, 15, R.color.ink, false);
        Ui.weighted(row, label);

        label.setLabelFor(input.getId());
        row.addView(input, a.dp(92), Ui.WRAP);
        return row;
    }

    private RangeInput inputFor(RunApp.NumberOption option) {
        RangeInput input = new RangeInput(a, option.min, option.max);
        input.setId(View.generateViewId());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | (option.integer ? 0 : InputType.TYPE_NUMBER_FLAG_DECIMAL));
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setBackgroundTintList(null);
        input.setBackgroundResource(R.drawable.strength_input);
        Ui.pad(input, 10, 4);
        input.setGravity(Gravity.CENTER);
        input.setTextSize(16);
        input.setTextColor(a.getColor(R.color.ink));
        input.setMinHeight(a.dp(42));
        input.setHint(option.min + "–" + option.max);
        input.setSelectAllOnFocus(true);
        input.setText(displayValue(option));
        return input;
    }

    private LinearLayout numberInput(RunApp.NumberOption option) {
        RangeInput input = inputFor(option);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (s.length() == 0 || ".".contentEquals(s)) { input.setOutOfRange(false); return; }
                float value = readValue(input);
                boolean valid = value >= option.min && value <= option.max;
                input.setOutOfRange(!valid);
                if (valid && value != app.value(option)) app.preferences.edit().putFloat(option.key, value).apply();
            }
        });
        input.setOnFocusChangeListener((v, focused) -> {
            if (!focused) input.setText(displayValue(option));
        });
        return numberRow(option, input);
    }

    private void permission(LinearLayout parent, Access item) {
        LinearLayout row = Ui.row(a); Ui.clickable(row, R.color.surface, 10); Ui.pad(row, 0, 12);
        row.setMinimumHeight(a.dp(48));
        Ui.weighted(row, Ui.text(a, item.title, 16, R.color.ink, true));
        boolean granted = item.granted(a);
        // 系统电池优化名单与厂商省电策略可能独立，不能从前者推断后者。
        String action = granted ? "已开启" : (item == Access.BATTERY ? "去设置" : "去开启");
        row.setContentDescription(item.title + "，" + action + "。" + item.explanation);
        TextView state = Ui.text(a, action + "  ›", 16,
                granted ? R.color.muted : R.color.accent, true);
        state.setPadding(a.dp(8), 0, 0, 0);
        row.addView(state);
        row.setOnClickListener(v -> a.requestAccess(item));
        parent.addView(row);
    }

    private TextView option(LinearLayout parent, String label, String value, Runnable click) {
        LinearLayout row = Ui.row(a);
        row.setMinimumHeight(a.dp(52));
        Ui.weighted(row, Ui.text(a, label, 16, R.color.ink, false));
        TextView action = Ui.text(a, click == null ? value : value + "  ›", 15, R.color.muted, true);
        row.addView(action);
        if (click != null) {
            Ui.clickable(row, R.color.surface, 8);
            row.setOnClickListener(v -> click.run());
        }
        parent.addView(row);
        return action;
    }

    private void pick(String title, String[] values, int current, java.util.function.IntConsumer done) {
        new AlertDialog.Builder(a).setTitle(title).setSingleChoiceItems(values, current, (d, index) -> {
            done.accept(index); d.dismiss(); a.render();
        }).setNegativeButton("取消", null).show();
    }

    private void editPace() {
        LinearLayout row = Ui.row(a); row.setGravity(Gravity.CENTER); Ui.pad(row, 12, 8);
        NumberPicker minutes = wheel(1, 30, app.pace()/60);
        NumberPicker seconds = wheel(0, 59, app.pace()%60);
        seconds.setFormatter(n -> String.format(Locale.ROOT, "%02d", n));
        row.addView(minutes); row.addView(Ui.text(a, " 分 ", 16, R.color.muted, false));
        row.addView(seconds); row.addView(Ui.text(a, " 秒 / km", 16, R.color.muted, false));
        new AlertDialog.Builder(a).setTitle("目标配速").setView(row).setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    app.preferences.edit().putInt("pace", minutes.getValue()*60 + seconds.getValue()).apply();
                    a.render();
                }).show();
    }

    private NumberPicker wheel(int min, int max, int current) {
        NumberPicker picker = new NumberPicker(a);
        picker.setMinValue(min); picker.setMaxValue(max); picker.setValue(current);
        picker.setDescendantFocusability(NumberPicker.FOCUS_BLOCK_DESCENDANTS);
        return picker;
    }
}
