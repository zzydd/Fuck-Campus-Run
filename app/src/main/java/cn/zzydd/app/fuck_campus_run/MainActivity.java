package cn.zzydd.app.fuck_campus_run;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final String NO_TEMPLATES = "暂无可用模板，请先录入或导入轨迹";
    private static final String PREPARE_RECORDING = "prepare_recording";
    private static final int IMPORT_DOCUMENT = 201, EXPORT_DOCUMENT = 202;
    RunApp app;
    LinearLayout body, header;
    int tab;
    long detailId;
    private long pendingExportId;
    private String pendingMode;
    private boolean resumed, continueAfterGrant, checkUpdatesOnResume;
    private Access waitingForSettings;
    private Access explainingAccess;
    private AlertDialog accessDialog, privacyDialog, policyDetails, permissionGuideDialog, frameworkDialog;
    private boolean pendingPermissionScroll;
    private String pendingName;
    private String pendingPreviewKey;
    private boolean recalculateOnEntry;
    private LinearLayout pageArea, nav;
    private ScrollView pageScroll;
    private String scrollKey;
    private Bundle scrollPositions = new Bundle();
    private TrackView pagePreview;
    private SimulationPage simulationPage;
    private RecordingPage recordingPage;
    private String recordingDraft;
    private AlertDialog recordingExitDialog;
    private RangeInput blurOnTap;
    private float tapX, tapY;
    private final Handler timer = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        app = (RunApp)getApplication();
        checkUpdatesOnResume = state == null;
        tab = state == null ? getIntent().getIntExtra("tab", recordingSession() == null ? 0 : 1) : state.getInt("tab");
        recalculateOnEntry = state == null && !getIntent().hasExtra("tab");
        if (state != null) {
            detailId = state.getLong("detail");
            recordingDraft = state.getString("recordingDraft");
            if (state.containsKey("pageOffsets")) scrollPositions = state.getBundle("pageOffsets");
            pendingExportId = state.getLong("exportId");
            pendingMode = state.getString("pending");
            pendingName = state.getString("name");
            pendingPreviewKey = state.getString("previewKey");
            continueAfterGrant = state.getBoolean("continueAfterGrant");
            pendingPermissionScroll = state.getBoolean("pendingPermissionScroll");
            if (state.containsKey("settingsAccess")) waitingForSettings = Access.valueOf(state.getString("settingsAccess"));
            if (state.containsKey("explainAccess")) explainingAccess = Access.valueOf(state.getString("explainAccess"));
        }
        getWindow().setDecorFitsSystemWindows(false);
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(getColor(R.color.surface));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            var edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(0, edges.top, 0, 0);
            header.setPadding(edges.left + dp(20), dp(12), edges.right + dp(20), dp(12));
            pageArea.setPadding(edges.left, 0, edges.right, 0);
            nav.setPadding(edges.left, 0, edges.right, edges.bottom);
            return insets;
        });
        header = Ui.column(this);
        header.setBackgroundColor(getColor(R.color.surface));
        Ui.pad(header, 20, 12);
        root.addView(header, Ui.MATCH, Ui.WRAP);
        pageArea = Ui.column(this);
        pageArea.setBackgroundColor(getColor(R.color.page));
        root.addView(pageArea, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1));
        nav = Ui.row(this);
        nav.setBackgroundColor(getColor(R.color.surface));
        root.addView(nav, Ui.MATCH, Ui.WRAP);
        setContentView(root);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
            if (!app.privacyAccepted()) finishAndRemoveTask();
            else if (recordingPage != null) requestRecordingExit(true);
            else if (detailId != 0) openTab(1);
            else if (tab != 0) openTab(0);
            else finish();
        });
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER))
            checkUpdatesOnResume = true;
        if (Intent.ACTION_MAIN.equals(intent.getAction()) &&
                (pendingMode != null || waitingForSettings != null || explainingAccess != null)) {
            recalculateOnEntry = false;
            return;
        }
        recalculateOnEntry = Intent.ACTION_MAIN.equals(intent.getAction());
        tab = intent.getIntExtra("tab", recordingPage != null ? 1 : 0);
        if (tab != 2) pendingPermissionScroll = false;
        detailId = 0;
        pendingMode = null;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        float x = event.getX(), y = event.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            blurOnTap = null;
            if (tab == 2 && getCurrentFocus() instanceof RangeInput input) {
                Rect bounds = new Rect();
                input.getGlobalVisibleRect(bounds);
                if (!bounds.contains((int) x, (int) y)) {
                    blurOnTap = input;
                    tapX = x;
                    tapY = y;
                }
            }
        } else if (blurOnTap != null && (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN
                || Math.hypot(x - tapX, y - tapY) > ViewConfiguration.get(this).getScaledTouchSlop())) {
            blurOnTap = null;
        }

        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP && blurOnTap != null) {
            if (tab == 2) {
                if (getCurrentFocus() == blurOnTap) body.requestFocus();
                if (!(getCurrentFocus() instanceof RangeInput)) getWindow().getInsetsController().hide(WindowInsets.Type.ime());
            }
            blurOnTap = null;
        }
        return handled;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        rememberScroll();
        state.putBundle("pageOffsets", scrollPositions);
        state.putInt("tab", tab); state.putLong("detail", detailId);
        state.putString("recordingDraft", recordingDraft);
        state.putLong("exportId", pendingExportId);
        state.putString("pending", pendingMode); state.putString("name", pendingName);
        state.putString("previewKey", pendingPreviewKey);
        state.putBoolean("continueAfterGrant", continueAfterGrant);
        state.putBoolean("pendingPermissionScroll", pendingPermissionScroll);
        if (waitingForSettings != null) state.putString("settingsAccess", waitingForSettings.name());
        if (explainingAccess != null) state.putString("explainAccess", explainingAccess.name());
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (!app.privacyAccepted()) {
            render();
            showAgreement();
            return;
        }
        resumeContent();
    }

    void showAgreement() {
        if (privacyDialog != null) return;
        Runnable accept = app.privacyAccepted() ? null : () -> {
            app.acceptPrivacy();
            if (resumed) resumeContent();
        };
        privacyDialog = PrivacyPolicy.agreement(this, accept);
        privacyDialog.setOnDismissListener(d -> privacyDialog = null);
    }

    private void showPermissionGuide() {
        if (permissionGuideDialog != null) return;
        boolean updated = app.firstGuideDone();
        permissionGuideDialog = new AlertDialog.Builder(this)
                .setTitle(updated ? "权限设置更新" : "请先授予相关权限")
                .setMessage(updated ? "本次更新增加了几个新的权限请求\n建议转到设置进行授权"
                        : "本程序需要相关权限才能运行，请先前往设置页授予相关权限")
                .setCancelable(false)
                .setNegativeButton("稍后再说", (d, w) -> finishPermissionGuide(false))
                .setPositiveButton("前往设置", (d, w) -> finishPermissionGuide(true)).show();
        permissionGuideDialog.setOnDismissListener(d -> permissionGuideDialog = null);
    }

    private void finishPermissionGuide(boolean goToSettings) {
        app.completePermissionGuide();
        tab = goToSettings ? 2 : 0;
        pendingPermissionScroll = goToSettings;
        detailId = 0;
        pendingMode = null;
        continueAfterGrant = false;
        explainingAccess = null;
        waitingForSettings = null;
        if (goToSettings) scrollPositions.remove("tab/2");
        if (resumed) resumeContent();
    }

    void showPrivacyPolicy() {
        if (policyDetails == null) {
            policyDetails = PrivacyPolicy.details(this);
            policyDetails.setOnDismissListener(d -> policyDetails = null);
        }
    }

    private void resumeContent() {
        if (app.session == null && !app.startingService && (app.preview() == null ||
                (recalculateOnEntry && pendingMode == null && waitingForSettings == null))) {
            app.recalculatePreview();
        }
        recalculateOnEntry = false;
        if (app.needsPermissionGuide()) {
            render();
            if (pagePreview != null) pagePreview.resume();
            showPermissionGuide();
            return;
        }
        app.onSessionChanged = () -> {
            if (app.session == null && (app.preview() == null ||
                    !app.preview().plan().settings.equals(app.simulationSettings()))) app.recalculatePreview();
            render();
            app.updates.present(this);
        };
        app.onTracksChanged = () -> { if (tab != 2) render(); };
        app.onReplayPosition = this::updateReplayCursor;
        if (waitingForSettings != null) {
            boolean granted = waitingForSettings.granted(this);
            waitingForSettings = null;
            permissionReturned(granted);
        } else {
            resumePending();
        }
        if (explainingAccess != null) explainSettings(explainingAccess);
        if (recordingPage != null) recordingPage.map.resume();
        if (pagePreview != null) pagePreview.resume();
        if (RunService.END_RECORDING.equals(getIntent().getAction())) {
            getIntent().setAction(null);
            if (recordingPage != null && recordingSession() != null) requestRecordingExit(true);
        }
        timer.post(liveTick);
        app.updates.resume(this, checkUpdatesOnResume);
        checkUpdatesOnResume = false;
    }

    boolean canShowUpdate(boolean required) {
        if (!resumed || isFinishing() || isDestroyed()) return false;
        return required || hasWindowFocus() && app.session == null && !app.startingService && recordingPage == null
                && pendingMode == null && waitingForSettings == null && explainingAccess == null;
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && app != null) app.updates.present(this);
    }

    @Override protected void onPause() {
        resumed = false;
        app.updates.pause(this);
        rememberScroll();
        if (recordingPage != null) recordingPage.map.pause();
        if (pagePreview != null) pagePreview.pause();
        timer.removeCallbacks(liveTick);
        app.onSessionChanged = null;
        app.onReplayPosition = null;
        app.onTracksChanged = null;
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (permissionGuideDialog != null) permissionGuideDialog.dismiss();
        if (policyDetails != null) policyDetails.dismiss();
        if (privacyDialog != null) privacyDialog.dismiss();
        if (accessDialog != null) accessDialog.dismiss();
        if (frameworkDialog != null) frameworkDialog.dismiss();
        if (recordingExitDialog != null) recordingExitDialog.dismiss();
        if (pagePreview != null) pagePreview.destroy();
        super.onDestroy();
    }

    @Override protected void onStop() {
        super.onStop();
        recalculateOnEntry = !isChangingConfigurations() && !app.startingService &&
                pendingMode == null && waitingForSettings == null && explainingAccess == null;
    }

    void chooseImportFile() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        startActivityForResult(picker, IMPORT_DOCUMENT);
    }

    void chooseExportFile(Track.Summary track) {
        pendingExportId = track.id();
        String filename = track.name().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_") + TrackFile.EXTENSION;
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, filename);
        startActivityForResult(picker, EXPORT_DOCUMENT);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (!app.firstGuideDone()) return;
        if (requestCode != IMPORT_DOCUMENT && requestCode != EXPORT_DOCUMENT) return;
        recalculateOnEntry = false;
        long id = pendingExportId;
        if (requestCode == EXPORT_DOCUMENT) pendingExportId = 0;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == IMPORT_DOCUMENT) app.importTrack(data.getData());
        else app.exportTrack(id, data.getData());
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (!app.firstGuideDone()) return;
        Access item = Access.fromRequest(code);
        if (item == null) return;
        boolean granted = item.granted(this);
        if (!granted && results.length > 0 && !shouldShowRequestPermissionRationale(item.runtimePermission())) {
            explainSettings(item);
        } else permissionReturned(granted);
    }

    private void permissionReturned(boolean granted) {
        if (!granted) pendingMode = null;
        continueAfterGrant = granted && pendingMode != null;
        if (resumed) resumePending();
    }

    private void resumePending() {
        if (continueAfterGrant && pendingMode != null && app.session == null && !app.startingService) {
            continueAfterGrant = false;
            launchIfReady();
        } else {
            if (app.session != null || app.startingService) pendingMode = null;
            render();
        }
    }

    void openTab(int target) {
        if (target == 0 && canRecalculate() && app.preview() != null
                && !app.preview().plan().settings.equals(app.simulationSettings())) app.recalculatePreview();
        tab = target;
        if (target != 2) pendingPermissionScroll = false;
        detailId = 0; pendingMode = null; render();
    }

    private void rememberScroll() {
        if (pageScroll != null && pageScroll.isLaidOut()) {
            int y = pageScroll.getScrollY();
            if (y == 0) scrollPositions.remove(scrollKey);
            else scrollPositions.putInt(scrollKey, y);
        }
    }

    private void restoreScroll(ScrollView scroll, View target) {
        pageScroll = scroll;
        scrollKey = tab == 1 && detailId != 0 ? "detail/" + detailId : "tab/" + tab;
        int y = scrollPositions.getInt(scrollKey);
        if (target == null && y == 0) return;
        scroll.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int oldL, int oldT, int oldR, int oldB) {
                scroll.removeOnLayoutChangeListener(this);
                if (target != null) {
                    pendingPermissionScroll = false;
                    scroll.smoothScrollTo(0, target.getTop() - scroll.getChildAt(0).getPaddingTop());
                } else scroll.scrollTo(0, y);
            }
        });
    }

    TrackView previewMap(List<Track.Fix> points) {
        pagePreview = new TrackView(this, points);
        return pagePreview;
    }

    void render() {
        if (!app.firstGuideDone()) tab = 0;
        RunService s = app.session;
        if (tab == 0 && simulationPage != null && simulationPage.preview == app.preview()) {
            simulationPage.updateControls();
            updateLive();
            return;
        }
        RunService recorder = recordingSession();
        if (recorder != null) recordingDraft = null;
        String name = recorder != null ? recorder.title : recordingDraft;
        boolean recording = tab == 1 && name != null && (recorder != null || s == null);
        boolean startingRecording = app.startingService || RunService.RECORD.equals(pendingMode);
        if (recording && recordingPage != null && recordingPage.name.equals(name)) {
            recordingPage.bind(recorder, startingRecording);
            return;
        }
        rememberScroll();
        pageScroll = null;
        recordingPage = null;
        simulationPage = null;
        if (pagePreview != null) pagePreview.destroy();
        pagePreview = null;
        header.removeAllViews();
        header.setVisibility(recording ? View.GONE : View.VISIBLE);
        pageArea.removeAllViews();
        nav.removeAllViews();
        if (recording) {
            recordingPage = new RecordingPage(this, name);
            pageArea.addView(recordingPage, Ui.MATCH, Ui.MATCH);
            recordingPage.bind(recorder, startingRecording);
            if (resumed) recordingPage.map.resume();
            return;
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true); scroll.setVerticalScrollBarEnabled(false);
        body = Ui.column(this); Ui.pad(body, 20, 20);
        scroll.addView(body);
        pageArea.addView(scroll, Ui.MATCH, Ui.MATCH);
        View scrollTarget = null;
        switch (tab) {
            case 1 -> new RecordingsPage(this).show();
            case 2 -> {
                View permissions = new SettingsPage(this).show();
                if (pendingPermissionScroll) scrollTarget = permissions;
            }
            default -> {
                simulationPage = new SimulationPage(this, app.preview());
                simulationPage.show();
            }
        }
        restoreScroll(scroll, scrollTarget);
        if (resumed && pagePreview != null) pagePreview.resume();
        String[] names = {"模拟", "录入", "设置"};
        for (int i = 0; i < names.length; i++) {
            int index = i;
            boolean selected = tab == i;
            LinearLayout item = Ui.column(this);
            item.setGravity(Gravity.CENTER);
            Ui.clickable(item, selected ? R.color.pale : R.color.surface, 15);
            item.setSelected(selected);
            item.setContentDescription(names[i] + (selected ? "，已选中" : ""));
            item.addView(new Ui.NavIcon(this, i, selected ? R.color.accent : R.color.muted), dp(24), dp(24));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(52), 1);
            size.setMargins(dp(6), dp(5), dp(6), dp(5));
            nav.addView(item, size);
            item.setOnClickListener(v -> openTab(index));
        }
        updateLive();
    }

    void heading(String title) {
        header.addView(Ui.text(this, title, 31, R.color.ink, true));
    }

    int dp(float n) { return Ui.dp(this, n); }
    void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    void openAuthorProfile() {
        String uid = "543085311";
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("bilibili://space/" + uid))
                    .addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER));
        } catch (ActivityNotFoundException e) {
            openWebLink("https://space.bilibili.com/" + uid + "?");
        }
    }

    void openWebLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            toast("未找到可打开此链接的应用");
        }
    }

    private RunService recordingSession() {
        RunService s = app.session;
        return s != null && s.phase == RunService.Phase.RECORDING ? s : null;
    }

    void prepareRecording(String name) {
        if (app.session != null || app.startingService) { toast("请先结束当前任务"); return; }
        recordingDraft = name;
        openTab(1);
        requestRecordingPreviewAccess();
    }

    void requestRecordingPreviewAccess() {
        if (pendingMode != null || app.startingService || app.session != null) return;
        Access missing = Access.firstMissing(this, false);
        if (missing != null) {
            pendingMode = PREPARE_RECORDING;
            requestAccess(missing);
        }
    }

    void beginRecording(String name) { begin(RunService.RECORD, name, null); }

    void requestRecordingExit(boolean confirmExit) {
        if (recordingExitDialog != null) return;
        RunService recorder = recordingSession();
        String problem = recorder == null ? "尚未开始录入。" : recorder.recordingProblem();
        if (!confirmExit && problem == null) {
            leaveRecording();
            return;
        }
        boolean invalid = recorder != null && problem != null;
        String message = problem == null ? "退出后将保存当前轨迹。" :
                problem + (invalid ? "要继续录入吗？" : "要退出录入页面吗？");
        recordingExitDialog = new AlertDialog.Builder(this)
                .setTitle(invalid ? "轨迹暂时无法保存" : "退出录入？")
                .setMessage(message)
                .setNegativeButton(problem == null ? "保存并退出" : "退出录入", (d, w) -> leaveRecording())
                .setPositiveButton(recorder == null ? "继续准备" : "继续录入", null)
                .setOnDismissListener(d -> recordingExitDialog = null)
                .show();
    }

    private void leaveRecording() {
        RunService recorder = recordingSession();
        recordingDraft = null;
        pendingMode = null;
        continueAfterGrant = false;
        detailId = 0;
        tab = 1;
        if (recorder != null) {
            recorder.finishSession(false);
        } else {
            // 开始命令若还在主线程队列里，将已确认的退出排在它之后。
            if (app.startingService) startService(new Intent(this, RunService.class).setAction(RunService.END_RECORDING));
            render();
        }
    }

    void beginReplay(RunApp.Preview shown) {
        if (shown == null) { toast(NO_TEMPLATES); return; }
        begin(RunService.REPLAY, null, shown.key());
    }

    private void begin(String mode, String name, String previewKey) {
        if (app.startingService || pendingMode != null || app.session != null) return;
        pendingMode = mode; pendingName = name; pendingPreviewKey = previewKey;
        launchIfReady();
    }

    private void launchIfReady() {
        if (app.updates.required()) {
            pendingMode = null;
            return;
        }
        boolean replay = RunService.REPLAY.equals(pendingMode);
        if (replay && (app.preview() == null || !app.preview().key().equals(pendingPreviewKey))) {
            pendingMode = null;
            toast("模拟预览已更新，请确认当前路径后再启动");
            render();
            return;
        }
        Access missing = Access.firstMissing(this, replay);
        if (missing != null) {
            requestAccess(missing);
            return;
        }
        if (PREPARE_RECORDING.equals(pendingMode)) {
            pendingMode = null;
            render();
            return;
        }
        Intent start = new Intent(this, RunService.class).setAction(pendingMode);
        if (replay) start.putExtra(RunService.PREVIEW_KEY, pendingPreviewKey);
        else start.putExtra("name", pendingName);
        pendingMode = null; detailId = 0; tab = replay ? 0 : 1;
        app.startingService = true;
        try {
            startForegroundService(start);
        } catch (IllegalStateException | SecurityException e) {
            app.startingService = false; toast("启动任务失败：" + e.getMessage());
        }
        render();
    }

    void requestAccess(Access item) {
        if (item.requestRuntime(this)) return;
        if (pendingMode != null || item == Access.MOCK || item == Access.BATTERY || item == Access.INSTALL
                || (item == Access.OVERLAY && !item.granted(this))) explainSettings(item);
        else openAccessSettings(item);
    }

    private void openAccessSettings(Access item) {
        waitingForSettings = item;
        if (!item.openSettings(this)) {
            waitingForSettings = null;
            permissionReturned(false);
        }
    }

    void openFrameworkScope() {
        if (frameworkDialog != null) return;
        app.openFrameworkScope(problem -> {
            if (isFinishing() || isDestroyed()) return;
            frameworkDialog = new AlertDialog.Builder(this)
                    .setTitle(problem.title()).setMessage(problem.message())
                    .setPositiveButton("知道了", null)
                    .setOnDismissListener(d -> frameworkDialog = null)
                    .show();
        });
    }

    private void explainSettings(Access item) {
        explainingAccess = item;
        if (!resumed || accessDialog != null) return;
        accessDialog = new AlertDialog.Builder(this).setTitle(item.settingsTitle())
                .setMessage(item.settingsInstructions(this))
                .setNegativeButton("取消", (d, w) -> cancelSettingsPrompt())
                .setOnCancelListener(d -> cancelSettingsPrompt())
                .setOnDismissListener(d -> accessDialog = null)
                .setPositiveButton("确定", (d, w) -> {
                    explainingAccess = null;
                    openAccessSettings(item);
                }).show();
    }

    private void cancelSettingsPrompt() {
        explainingAccess = null;
        permissionReturned(false);
    }

    boolean canRecalculate() {
        return !app.startingService && pendingMode == null &&
                (app.session == null || app.session.phase == RunService.Phase.RECORDING);
    }

    void recalculatePreview() {
        if (!canRecalculate()) return;
        app.recalculatePreview();
        if (app.preview() == null) toast(NO_TEMPLATES);
        render();
    }

    void useTemplate(long id) {
        if (!canRecalculate()) return;
        app.preferences.edit().putLong(RunApp.SELECTED_TEMPLATE, id).apply();
        app.recalculatePreview();
        openTab(0);
    }

    void chooseTemplate() {
        List<Track.Summary> tracks = app.templates();
        if (tracks.isEmpty()) { toast(NO_TEMPLATES); return; }
        String[] labels = new String[tracks.size() + 1];
        labels[0] = "随机选择";
        int current = 0;
        long selected = app.preferences.getLong(RunApp.SELECTED_TEMPLATE, 0);
        for (int i = 0; i < tracks.size(); i++) {
            Track.Summary track = tracks.get(i);
            labels[i + 1] = track.name() + "  ·  " + Track.km(track.meters()) + " km";
            if (selected == track.id()) current = i + 1;
        }
        new AlertDialog.Builder(this).setTitle("选择模板并重算").setSingleChoiceItems(labels, current, (dialog, which) -> {
            dialog.dismiss();
            useTemplate(which == 0 ? 0 : tracks.get(which - 1).id());
        }).setNegativeButton("取消", null).show();
    }

    void nameDialog(String title, String initial, String action, Consumer<String> done) {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(initial); input.selectAll();
        LinearLayout wrap = Ui.column(this); Ui.pad(wrap, 20, 8); wrap.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(wrap)
                .setNegativeButton("取消", null).setPositiveButton(action, null).create();
        dialog.setOnShowListener(e -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) { input.setError("请输入轨迹名称"); return; }
            dialog.dismiss(); done.accept(value);
        }));
        dialog.show();
    }

    Button action(LinearLayout parent, String text, boolean primary, Runnable click) {
        Button button = Ui.button(this, text, primary);
        parent.addView(button, Ui.MATCH, dp(primary ? 56 : 48));
        button.setOnClickListener(v -> click.run());
        return button;
    }

    private final Runnable liveTick = new Runnable() {
        @Override public void run() { updateLive(); timer.postDelayed(this, 500); }
    };

    private void updateLive() {
        if (recordingPage != null) {
            recordingPage.update();
            return;
        }
        if (simulationPage != null) simulationPage.updateLive();
    }

    private void updateReplayCursor() {
        RunService s = app.session;
        if (simulationPage != null && pagePreview != null && s != null)
            pagePreview.setCursor(s.observed, s.mapBearing);
    }
}
