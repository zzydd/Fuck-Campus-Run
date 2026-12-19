package cn.zzydd.app.fuck_campus_run;

import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class RecordingPage extends LinearLayout {
    final String name;
    final RecordingMap map;
    private RunService session;
    private final Button recordButton;
    private final TextView time, distance, count, status;
    private int mapped;

    RecordingPage(MainActivity a, String name) {
        super(a);
        this.name = name;
        setOrientation(VERTICAL);
        setBackgroundColor(a.getColor(R.color.surface));
        LinearLayout top = Ui.row(a);
        Ui.pad(top, 16, 10);
        TextView title = Ui.text(a, name, 18, R.color.ink, true);
        title.setSingleLine(); title.setEllipsize(TextUtils.TruncateAt.END);
        Ui.weighted(top, title);
        status = Ui.text(a, "正在定位", 14, R.color.accent, true);
        Ui.pad(status, 8, 4); top.addView(status);
        addView(top, Ui.MATCH, Ui.WRAP);

        map = new RecordingMap(a);
        addView(map, new LayoutParams(Ui.MATCH, 0, 1));

        LinearLayout bottom = Ui.column(a);
        Ui.pad(bottom, 16, 14);
        LinearLayout metrics = Ui.row(a);
        time = metric(a, metrics, "时长（分:秒）");
        time.setText(Track.clock(0));
        distance = metric(a, metrics, "距离（米）");
        count = metric(a, metrics, "定位点");
        bottom.addView(metrics); Ui.gap(bottom, 14);
        recordButton = a.action(bottom, "开始录入", true, () -> {
            if (session == null) a.beginRecording(name);
            else a.requestRecordingExit(false);
        });
        addView(bottom, Ui.MATCH, Ui.WRAP);
    }

    private TextView metric(MainActivity a, LinearLayout row, String label) {
        LinearLayout column = Ui.column(a);
        column.setGravity(Gravity.CENTER);
        TextView value = Ui.text(a, "0", 24, R.color.ink, true);
        column.addView(value); Ui.gap(column, 3);
        column.addView(Ui.text(a, label, 13, R.color.muted, false));
        Ui.weighted(row, column);
        return value;
    }

    void bind(RunService recording, boolean starting) {
        session = recording;
        setKeepScreenOn(recording == null);
        map.bind(recording);
        recordButton.setText(recording == null ? "开始录入" : "结束并保存");
        recordButton.setEnabled(recording != null || !starting);
        if (recording != null) status.setText(recording.recorded.isEmpty() ? "等待 GPS" : "正在录入");
        update();
    }

    void update() {
        if (session == null) {
            String text = recordButton.isEnabled() ? map.previewStatus() : "正在启动";
            if (!TextUtils.equals(status.getText(), text)) status.setText(text);
            return;
        }
        time.setText(Track.clock(session.elapsed() / 1000));
        int size = session.recorded.size();
        if (mapped == size) return;
        status.setText("正在录入");
        distance.setText(Long.toString(Math.round(session.recordedMeters)));
        count.setText(Integer.toString(size));
        map.updateTrack();
        mapped = size;
    }
}
