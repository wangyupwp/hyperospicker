package cn.wangyupwp.hyperospicker;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.BadParcelableException;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;

import io.github.libxposed.api.XposedModule;

import static cn.wangyupwp.hyperospicker.PickerLog.Event.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public final class PickerModule extends XposedModule {
    static final String HYPER_OPEN_DOCUMENT = "hyper.intent.action.OPEN_DOCUMENT";
    static final String USER_SELECT_IMAGES_FOR_APP = "android.provider.action.USER_SELECT_IMAGES_FOR_APP";
    private static final String TAG = "HyperOSPicker";
    private static final String[] DOCUMENTS_PACKAGES = {
            "com.android.documentsui", "com.google.android.documentsui"
    };

    private String processName;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        String host = param.getPackageName();
        if (!host.equals(processName) && (processName == null || !processName.startsWith(host + ":"))) {
            return;
        }

        switch (host) {
            case PickerLog.PHOTOS -> register(param, "com.android.photopicker.hyper.HyperMainActivity", true);
            case PickerLog.XIAOMI_FILES -> register(param, "com.android.fileexplorer.picker.PickMainNavigatorActivity", false);
            default -> { }
        }
    }

    private void register(PackageReadyParam param, String className, boolean photo) {
        try {
            Class<? extends Activity> picker = Class.forName(className, false, param.getClassLoader())
                    .asSubclass(Activity.class);
            Method onCreate = findOnCreate(picker);
            // An inherited onCreate already is the lifecycle implementation. Otherwise run
            // the superclass method so ComponentActivity also restores its AndroidX state.
            Method lifecycleOnCreate = onCreate.getDeclaringClass() == picker
                    ? findOnCreate(picker.getSuperclass()) : onCreate;
            var lifecycleInvoker = getInvoker(lifecycleOnCreate).setType(Invoker.Type.ORIGIN);
            var finishInvoker = getInvoker(Activity.class.getDeclaredMethod("finish"))
                    .setType(Invoker.Type.ORIGIN);
            hook(onCreate).intercept(chain -> {
                if (!(chain.getThisObject() instanceof Activity activity)
                        || activity.getClass() != picker) {
                    return chain.proceed();
                }
                ComponentName resultReceiver = activity.getCallingActivity();
                String callerPackage = PickerLog.callerPackage(activity, resultReceiver);
                boolean restored = chain.getArg(0) != null;
                PickerTrace trace = new PickerTrace(activity, resultReceiver, restored);
                if (restored) {
                    trace.record(activity, callerPackage, SKIPPED_REQUEST, "RESTORED_ACTIVITY");
                    return chain.proceed();
                }
                List<Intent> candidates = resolveRequests(activity, photo, resultReceiver, callerPackage, trace);
                if (candidates.isEmpty()) {
                    return chain.proceed();
                }

                // Complete the framework lifecycle before transferring the original result target.
                try {
                    lifecycleInvoker.invokeSpecial(activity, (Bundle) null);
                    trace.add("initialize", "ok");
                } catch (Exception | LinkageError failed) {
                    trace.record(activity, callerPackage, INITIALIZE_FAILED, trace.exception("initialize", failed));
                    log(Log.WARN, TAG, "Could not initialize the forwarding activity", failed);
                    return chain.proceed();
                }

                // After superclass onCreate, never reenter the vendor picker.
                if (activity.isFinishing()) {
                    trace.add("finishingAfterInitialize", "true");
                    trace.record(activity, callerPackage, SOURCE_FINISHING, null);
                    return null;
                }
                try {
                    if (!launchDocuments(activity, candidates, callerPackage, trace)) {
                        log(Log.WARN, TAG, "DocumentsUI rejected the forwarded request");
                    }
                } finally {
                    try {
                        finishInvoker.invokeSpecial(activity);
                    } catch (Exception | LinkageError failed) {
                        String closeError = trace.exception("close", failed);
                        log(Log.WARN, TAG, "Could not close the forwarding activity", failed);
                        try {
                            activity.finish();
                            trace.add("closeFallback", "returned");
                        } catch (RuntimeException closeFailed) {
                            trace.exception("closeFallback", closeFailed);
                            log(Log.WARN, TAG, "Picker finish failed", closeFailed);
                        }
                        trace.record(activity, callerPackage, CLOSE_FAILED, closeError);
                    }
                }
                return null;
            });
        } catch (ReflectiveOperationException | LinkageError | SecurityException | ClassCastException incompatible) {
            log(Log.WARN, TAG, "Picker unavailable: " + param.getPackageName());
        }
    }

    private static Method findOnCreate(Class<?> start) throws NoSuchMethodException {
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            try {
                return type.getDeclaredMethod("onCreate", Bundle.class);
            } catch (NoSuchMethodException inherited) {
                // The picker may inherit its implementation on some HyperOS builds.
            }
        }
        throw new NoSuchMethodException(start.getName() + ".onCreate(Bundle)");
    }

    private List<Intent> resolveRequests(
            Activity activity, boolean photo, ComponentName resultReceiver, String callerPackage, PickerTrace trace) {
        Intent original = activity.getIntent();
        String action = original == null ? null : original.getAction();
        if (USER_SELECT_IMAGES_FOR_APP.equals(action)) {
            trace.record(activity, callerPackage, SKIPPED_REQUEST, "MEDIA_PERMISSION");
            return List.of();
        }
        String skipReason = skipReason(activity, original, resultReceiver);
        if (skipReason != null) {
            trace.record(activity, callerPackage, SKIPPED_REQUEST, skipReason);
            return List.of();
        }

        String stage = "prepare";
        try {
            if (photo && !MediaStore.ACTION_PICK_IMAGES.equals(action) && !Intent.ACTION_GET_CONTENT.equals(action)) {
                trace.record(activity, callerPackage, SKIPPED_REQUEST, "UNSUPPORTED_ACTION");
                return List.of();
            }
            Intent forwarded = photo ? photoRequest(original, trace) : fileRequest(original);
            if (forwarded == null) {
                trace.record(activity, callerPackage, SKIPPED_REQUEST, photo ? "NEW_TASK" : "UNSUPPORTED_ACTION");
                return List.of();
            }
            trace.intent("forwarded", forwarded);
            forwarded.setComponent(null);

            var candidates = new ArrayList<Intent>(DOCUMENTS_PACKAGES.length);
            for (String packageName : DOCUMENTS_PACKAGES) {
                stage = "resolve." + packageName;
                forwarded.setPackage(packageName);
                ResolveInfo resolved = activity.getPackageManager().resolveActivity(
                        forwarded, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY));
                ActivityInfo target = resolved == null ? null : resolved.activityInfo;
                String candidate = candidateStatus(target, packageName);
                trace.add(stage, candidate);
                if (!"accepted".equals(candidate)) {
                    continue;
                }
                candidates.add(new Intent(forwarded)
                        .setComponent(new ComponentName(target.packageName, target.name)));
            }
            trace.add("candidateCount", Integer.toString(candidates.size()));
            if (candidates.isEmpty()) {
                trace.record(activity, callerPackage, NO_DOCUMENTS_UI, null);
            }
            return candidates;
        } catch (SecurityException | IllegalArgumentException | BadParcelableException unavailable) {
            trace.record(activity, callerPackage, RESOLVE_FAILED, trace.exception(stage, unavailable));
            log(Log.WARN, TAG, "Could not resolve DocumentsUI");
            return List.of();
        }
    }

    private static String skipReason(Activity activity, Intent original, ComponentName resultReceiver) {
        if (activity.isFinishing()) {
            return "PICKER_FINISHING";
        }
        if (resultReceiver == null) {
            return "NO_RESULT_RECEIVER";
        }
        if (original == null) {
            return "MISSING_REQUEST";
        }
        return original.getSelector() == null ? null : "INTENT_SELECTOR";
    }

    private static boolean launchDocuments(
            Activity activity, List<Intent> candidates, String callerPackage, PickerTrace trace) {
        String lastException = null;
        for (Intent request : candidates) {
            ComponentName target = request.getComponent();
            String stage = "launch." + target.getPackageName();
            trace.add(stage + ".activity", target.getClassName());
            try {
                activity.startActivity(request);
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                // The resolved component can disappear before launch. Try the other system package.
                lastException = trace.exception(stage, unavailable);
                continue;
            } catch (RuntimeException rejected) {
                // The framework may have accepted the launch before reporting an error.
                lastException = trace.exception(stage, rejected);
                break;
            }
            trace.add(stage, "returned");
            trace.record(activity, callerPackage, FORWARDED, target.getPackageName());
            return true;
        }
        trace.record(activity, callerPackage, LAUNCH_FAILED, lastException);
        return false;
    }

    private static String candidateStatus(ActivityInfo target, String packageName) {
        if (target == null) {
            return "no_match";
        }
        if (!packageName.equals(target.packageName)) {
            return "unexpected_package";
        }
        if (!target.enabled) {
            return "disabled";
        }
        if (!target.exported) {
            return "not_exported";
        }
        int systemFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        return target.applicationInfo != null && (target.applicationInfo.flags & systemFlags) != 0
                ? "accepted" : "not_system_app";
    }

    private static Intent photoRequest(Intent original, PickerTrace trace) {
        if ((original.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0) {
            return null;
        }
        Intent forwarded = new Intent(original);
        forwarded.setAction(Intent.ACTION_OPEN_DOCUMENT);
        forwarded.addCategory(Intent.CATEGORY_OPENABLE);
        String mimeType = original.getType();
        if (mimeType == null || (!mimeType.startsWith("image/") && !mimeType.startsWith("video/"))) {
            forwarded.setDataAndType(original.getData(), "*/*");
            forwarded.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        }
        int maxItems = original.getIntExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 1);
        trace.add("photo.requestedMaxItems", Integer.toString(maxItems));
        if (maxItems > 1) {
            forwarded.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        return forwarded.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
    }

    private static Intent fileRequest(Intent original) {
        String action = original.getAction();
        if (HYPER_OPEN_DOCUMENT.equals(action)) {
            return new Intent(original)
                    .setAction(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
        }
        if (!Intent.ACTION_GET_CONTENT.equals(action) && !Intent.ACTION_OPEN_DOCUMENT.equals(action)
                && !Intent.ACTION_CREATE_DOCUMENT.equals(action)
                && !Intent.ACTION_OPEN_DOCUMENT_TREE.equals(action)) {
            return null;
        }
        return new Intent(original).setFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
    }
}
