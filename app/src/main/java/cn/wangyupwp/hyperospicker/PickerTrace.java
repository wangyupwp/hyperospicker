package cn.wangyupwp.hyperospicker;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.provider.MediaStore;

import java.util.Locale;
import java.util.regex.Pattern;

final class PickerTrace {
    private static final int MAX_LENGTH = 4096;
    private static final Pattern SAFE_TEXT = Pattern.compile("[a-zA-Z0-9_.$ /:=+,;()<>\\-\\n]*");
    private final StringBuilder lines = new StringBuilder();
    private final long started = SystemClock.elapsedRealtime();

    PickerTrace(Activity activity, ComponentName receiver, boolean restored) {
        add("request", android.os.Process.myPid() + "-" + SystemClock.elapsedRealtimeNanos());
        add("androidSdk", Integer.toString(Build.VERSION.SDK_INT));
        add("pickerActivity", activity.getClass().getName());
        add("restoredActivity", Boolean.toString(restored));
        add("finishingAtEntry", Boolean.toString(activity.isFinishing()));
        add("resultReceiver", receiver == null ? "absent" : receiver.getPackageName());
        Intent original = activity.getIntent();
        add("originalIntent", original == null ? "absent" : "present");
        if (original != null) {
            intent("original", original);
            add("selector", original.getSelector() == null ? "absent" : "present");
        }
    }

    void intent(String stage, Intent intent) {
        add(stage + ".action", actionName(intent.getAction()));
        add(stage + ".flags", String.format(Locale.ROOT, "0x%08x", intent.getFlags()));
        add(stage + ".mimeGroup", mimeGroup(intent.getType()));
    }

    void add(String field, String value) {
        if (lines.length() != 0) {
            lines.append('\n');
        }
        lines.append(field).append('=').append(value);
    }

    String exception(String stage, Throwable failure) {
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        String type = cause.getClass().getName();
        add(stage + ".exception", type);
        StackTraceElement[] stack = cause.getStackTrace();
        for (int i = 0; i < Math.min(3, stack.length); i++) {
            StackTraceElement frame = stack[i];
            add(stage + ".frame", frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
        }
        return type;
    }

    void record(Activity activity, String callerPackage, PickerLog.Event event, String detail) {
        String snapshot = lines + "\nelapsedMs=" + (SystemClock.elapsedRealtime() - started);
        PickerLog.record(activity, callerPackage, event, detail, snapshot);
    }

    static String clean(String value) {
        return value != null && value.length() <= MAX_LENGTH && SAFE_TEXT.matcher(value).matches() ? value : null;
    }

    private static String actionName(String action) {
        if (action == null) {
            return "absent";
        }
        return switch (action) {
            case Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_OPEN_DOCUMENT_TREE,
                    Intent.ACTION_CREATE_DOCUMENT, Intent.ACTION_PICK, Intent.ACTION_VIEW,
                    Intent.ACTION_MAIN, MediaStore.ACTION_PICK_IMAGES, PickerModule.HYPER_OPEN_DOCUMENT,
                    PickerModule.USER_SELECT_IMAGES_FOR_APP -> action;
            default -> "other";
        };
    }

    private static String mimeGroup(String type) {
        if (type == null) {
            return "absent";
        }
        if ("*/*".equals(type)) {
            return "any";
        }
        int separator = type.indexOf('/');
        if (separator > 0) {
            return switch (type.substring(0, separator)) {
                case "image", "video", "audio", "text", "application" -> type.substring(0, separator);
                default -> "other";
            };
        }
        return "other";
    }
}
