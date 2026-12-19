package cn.zzydd.app.fuck_campus_run;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

final class FrameworkScope {
    private FrameworkScope() {}
    record Problem(String title, String message) {}
    private static final Problem NO_ROOT = new Problem("框架设置", "无法获取ROOT权限");

    // 只在点击时查询运行中的框架。独立管理器可能在更换框架后仍然留在设备上。
    static String command(String applicationId, int uid) {
        int userId = uid / 100_000; // Android UserHandle.PER_USER_RANGE
        return String.format(Locale.ROOT, """
                [ "$(/system/bin/id -u)" = 0 ] || exit 1
                lsp=$(/system/bin/pidof lspd)
                vector=$(/system/bin/pidof vectord)
                if [ -n "$lsp" ] && [ -n "$vector" ]; then exit 21; fi
                if [ -n "$vector" ]; then
                    manager=org.matrix.vector.manager
                elif [ -n "$lsp" ]; then
                    manager=org.lsposed.manager
                    # Vector 2.1 沿用 lspd，管理器已更名。只匹配安装脚本里的标识，不执行脚本。
                    dir=/data/adb/modules/zygisk_vector
                    if [ ! -e "$dir/disable" ] && [ ! -e "$dir/remove" ] &&
                        /system/bin/grep -Fq org.matrix.vector.manager "$dir/action.sh" 2>/dev/null; then
                        manager=org.matrix.vector.manager
                    fi
                else
                    # 无运行进程时只检查框架安装标记，避免误启动 Shell 的系统报错页面。
                    [ -x /data/adb ] || exit 23
                    for base in /data/adb/modules /data/adb/modules_update; do
                        [ -d "$base" ] || continue
                        [ -x "$base" ] || exit 23
                        for name in zygisk_vector zygisk_lsposed riru_lsposed lsposed; do
                            [ -f "$base/$name/module.prop" ] && exit 20
                        done
                    done
                    exit 22
                fi
                echo "manager=$manager"
                component=$(/system/bin/cmd package resolve-activity --brief --components --user current \
                    -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p "$manager")
                case "$component" in
                    "$manager"/*) category=android.intent.category.LAUNCHER ;;
                    *) component=com.android.shell/.BugreportWarningActivity
                       category="$manager.LAUNCH_MANAGER" ;;
                esac
                exec /system/bin/am start -W --user current --activity-single-top -a android.intent.action.MAIN \
                    -c "$category" -d 'module://%s:%d' -n "$component"
                """, applicationId, userId);
    }

    static Problem open(String applicationId, int uid) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", command(applicationId, uid)).redirectErrorStream(true).start();
            if (!process.waitFor(30, TimeUnit.SECONDS)) return new Problem("框架设置", "打开框架设置超时");
            try (var output = process.getInputStream()) {
                return problem(process.exitValue(), new String(output.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IOException | SecurityException e) {
            return NO_ROOT;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Problem("框架设置", "打开框架设置已中断");
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    static Problem problem(int exitCode, String output) {
        if (exitCode == 22) return new Problem("未安装模块", "未检测到 LSPosed 或 Vector 模块，暂时无法打开作用域设置。");
        if (exitCode == 20) return new Problem("模块未运行", "检测到 LSPosed 或 Vector 安装记录，但框架尚未运行。");
        if (exitCode == 21) return new Problem("框架设置", "多个框架正在运行，请从管理器打开作用域。");
        if (exitCode == 23) return new Problem("框架设置", "无法检查模块安装状态，请检查 Root 授权。");
        if (!output.contains("manager=")) return NO_ROOT;
        if (exitCode == 0 && output.lines().anyMatch(line -> line.trim().equals("Status: ok"))) return null;
        return new Problem("框架设置", "无法打开框架设置，请检查管理器是否可用。");
    }
}
