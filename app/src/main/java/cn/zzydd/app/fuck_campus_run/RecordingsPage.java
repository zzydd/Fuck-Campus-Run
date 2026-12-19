package cn.zzydd.app.fuck_campus_run;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

final class RecordingsPage {
    private final MainActivity a;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM月dd日 HH:mm")
            .withZone(ZoneId.systemDefault());
    RecordingsPage(MainActivity activity) { a = activity; }

    void show() {
        List<Track.Summary> rows = a.app.store.all();
        if (a.detailId != 0) {
            for (Track.Summary row : rows) if (row.id() == a.detailId) { detail(row); return; }
            a.detailId = 0;
        }
        LinearLayout bar = Ui.row(a);
        TextView add = Ui.text(a, "新增", 16, R.color.accent, true);
        Ui.clickable(add, R.color.pale, 13); Ui.pad(add, 16, 10);
        add.setGravity(Gravity.CENTER); add.setMinHeight(a.dp(44));
        add.setOnClickListener(v -> chooseAddMode());
        Ui.weighted(bar, Ui.text(a, "模板", 30, R.color.ink, true));
        bar.addView(add);
        a.header.addView(bar);

        int shown = 0;
        LinearLayout list = Ui.card(a, R.color.surface);
        Ui.pad(list, 12, 4);
        for (Track.Summary row : rows) {
            if (shown++ > 0) Ui.rule(list);
            list.addView(item(row));
        }
        if (shown > 0) a.body.addView(list);
    }

    private void chooseAddMode() {
        String title = "新增轨迹模板";
        new AlertDialog.Builder(a).setTitle(title).setItems(new String[]{"录制", "导入"}, (d, which) -> {
            if (which == 1) a.chooseImportFile();
            else if (a.app.session != null) a.toast("请先结束当前任务");
            else a.nameDialog(title, DATE.format(Instant.now()) + " 轨迹", "下一步", a::prepareRecording);
        }).setNegativeButton("取消", null).show();
    }

    private LinearLayout item(Track.Summary t) {
        LinearLayout row = Ui.row(a);
        LinearLayout label = Ui.column(a);
        Ui.clickable(label, R.color.surface, 8); Ui.pad(label, 6, 14);
        label.addView(Ui.text(a, t.name(), 17, R.color.ink, true));
        Ui.gap(label, 5);
        label.addView(Ui.text(a, Track.km(t.meters()) + " km   ·   " + Track.clock(t.durationMs()/1000)
                + "   ·   " + t.count() + " 点", 13, R.color.muted, false));
        label.setOnClickListener(v -> { a.detailId = t.id(); a.render(); });
        Ui.weighted(row, label);
        ImageButton more = new ImageButton(a);
        more.setImageResource(R.drawable.ic_more);
        more.setScaleType(ImageView.ScaleType.CENTER);
        more.setPadding(0, 0, 0, 0);
        more.setContentDescription(t.name() + "，更多操作");
        Ui.clickable(more, R.color.surface, 12);
        row.addView(more, a.dp(48), a.dp(48));
        more.setOnClickListener(v -> menu(t, more));
        return row;
    }

    private void menu(Track.Summary row, View anchor) {
        PopupMenu menu = new PopupMenu(a, anchor, Gravity.END, 0, R.style.RecordActionsMenu);
        menu.getMenu().add(0, 1, 0, "重命名");
        menu.getMenu().add(0, 2, 1, "导出");
        menu.getMenu().add(0, 3, 2, "删除");
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) {
                a.nameDialog("重命名轨迹", row.name(), "保存", name -> { a.app.store.rename(row.id(), name); a.render(); });
            } else if (item.getItemId() == 2) {
                a.chooseExportFile(row);
            } else {
                new AlertDialog.Builder(a).setTitle("删除这条轨迹？").setMessage(row.name())
                        .setNegativeButton("取消", null).setPositiveButton("删除", (d, w) -> {
                            a.app.store.delete(row.id());
                            if (a.app.preferences.getLong(RunApp.SELECTED_TEMPLATE, 0) == row.id())
                                a.app.preferences.edit().remove(RunApp.SELECTED_TEMPLATE).apply();
                            a.render();
                        }).show();
            }
            return true;
        });
        menu.show();
    }

    private void detail(Track.Summary t) {
        TextView back = Ui.text(a, "‹  录入", 16, R.color.accent, true);
        back.setMinHeight(a.dp(44)); back.setGravity(Gravity.CENTER_VERTICAL);
        back.setOnClickListener(v -> a.openTab(1));
        a.header.addView(back);
        a.heading(t.name());
        LinearLayout card = Ui.card(a, R.color.hero);
        TrackView plot = a.previewMap(a.app.store.points(t.id()));
        card.addView(plot, Ui.MATCH, a.dp(210));
        Ui.gap(card, 12);
        card.addView(Ui.text(a, Track.km(t.meters()) + " km", 30, R.color.on_hero, true));
        a.body.addView(card); Ui.gap(a.body, 12);
        LinearLayout info = Ui.card(a, R.color.surface);
        field(info, "录入时间", DATE.format(Instant.ofEpochMilli(t.startedAt())));
        field(info, "实录时长", Track.clock(t.durationMs()/1000));
        field(info, "平均配速", t.playable() ? Track.clock(Math.round(t.durationMs()/t.meters())) + " /km" : "—");
        field(info, "定位点", Integer.toString(t.count()));
        a.body.addView(info);
        if (t.playable()) {
            Ui.gap(a.body, 14);
            a.action(a.body, "用此模板重算", false, () -> a.useTemplate(t.id())).setEnabled(a.canRecalculate());
        }
    }

    private void field(LinearLayout parent, String name, String value) {
        LinearLayout row = Ui.row(a); Ui.pad(row, 0, 6);
        Ui.weighted(row, Ui.text(a, name, 14, R.color.muted, false));
        row.addView(Ui.text(a, value, 15, R.color.ink, true)); parent.addView(row);
    }
}
