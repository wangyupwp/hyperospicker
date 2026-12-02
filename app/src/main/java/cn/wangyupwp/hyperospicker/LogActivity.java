package cn.wangyupwp.hyperospicker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LogActivity extends Activity {
    private static final int EXPORT_REQUEST = 1;
    private static final DateTimeFormatter EXPORT_DATE = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss");
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private final DateFormat dateFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
    private ModuleUi ui;
    private LogAdapter adapter;
    private TextView emptyMessage;
    private Button refreshButton;
    private Button clearButton;
    private Button exportButton;
    private boolean loading;
    private boolean exporting;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ModuleUi(this);
        var root = ui.screen();
        var header = ui.column();
        header.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(10));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));
        header.addView(ui.action(R.string.back, false, view -> finish()),
                new LinearLayout.LayoutParams(-2, -2));

        TextView title = ui.text(32, R.color.module_text, true);
        title.setText(R.string.logs_title);
        title.setAccessibilityHeading(true);
        ui.append(header, title, 14);
        TextView summary = ui.text(14, R.color.module_secondary, false);
        summary.setText(getString(R.string.logs_retention, LogStore.LIMIT));
        ui.append(header, summary, 6);

        var toolbar = new LinearLayout(this);
        refreshButton = ui.action(R.string.logs_refresh, true, view -> load(false));
        clearButton = ui.action(R.string.logs_clear, false, view -> confirmClear());
        exportButton = ui.action(R.string.logs_export, false, view -> chooseExportLocation());
        toolbar.addView(refreshButton, new LinearLayout.LayoutParams(0, -2, 1));
        for (Button button : new Button[]{exportButton, clearButton}) {
            var params = new LinearLayout.LayoutParams(0, -2, 1);
            params.setMarginStart(ui.dp(8));
            toolbar.addView(button, params);
        }
        ui.append(header, toolbar, 10);

        var listArea = new FrameLayout(this);
        root.addView(listArea, new LinearLayout.LayoutParams(-1, 0, 1));
        var list = new ListView(this);
        list.setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(20));
        list.setClipToPadding(false);
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(ui.dp(8));
        adapter = new LogAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> showDetails(adapter.getItem(position)));
        listArea.addView(list, new FrameLayout.LayoutParams(-1, -1));

        emptyMessage = ui.text(16, R.color.module_secondary, false);
        emptyMessage.setGravity(Gravity.CENTER);
        emptyMessage.setPadding(ui.dp(24), ui.dp(16), ui.dp(24), ui.dp(16));
        listArea.addView(emptyMessage, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(emptyMessage);
        updateButtons();
    }

    @Override
    protected void onResume() {
        super.onResume();
        load(false);
    }

    @Override
    protected void onDestroy() {
        disk.shutdown();
        super.onDestroy();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.logs_clear)
                .setMessage(R.string.logs_clear_confirmation)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.logs_clear, (dialog, button) -> load(true))
                .show();
    }

    private void showDetails(LogStore.Entry entry) {
        var dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.logs_detail_title)
                .setMessage(details(entry))
                .setPositiveButton(android.R.string.ok, null)
                .show();
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            message.setTextIsSelectable(true);
        }
    }

    private void chooseExportLocation() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "HyperOSPicker-" + EXPORT_DATE.format(ZonedDateTime.now()) + ".txt");
        try {
            startActivityForResult(intent, EXPORT_REQUEST);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(this, R.string.logs_export_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == EXPORT_REQUEST && resultCode == RESULT_OK) {
            Uri destination = data == null ? null : data.getData();
            if (destination == null) {
                Toast.makeText(this, R.string.logs_export_failed, Toast.LENGTH_SHORT).show();
            } else {
                exportTo(destination);
            }
        }
    }

    private void exportTo(Uri destination) {
        exporting = true;
        updateButtons();
        disk.execute(() -> {
            int status;
            try {
                List<LogStore.Entry> entries = LogStore.get(getApplicationContext()).latest();
                try (var stream = getContentResolver().openOutputStream(destination, "wt")) {
                    if (stream == null) {
                        throw new IOException("Document provider returned no output stream");
                    }
                    try (var writer = new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8))) {
                        writer.write(getString(R.string.logs_export_header, getString(R.string.app_name), entries.size()));
                        writer.newLine();
                        for (LogStore.Entry entry : entries) {
                            writer.newLine();
                            writer.write(details(entry));
                            writer.newLine();
                        }
                    }
                }
                status = R.string.logs_export_success;
            } catch (IOException | RuntimeException unavailable) {
                status = R.string.logs_export_failed;
            }
            int message = status;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    exporting = false;
                    updateButtons();
                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void updateButtons() {
        boolean ready = !loading && !exporting;
        refreshButton.setEnabled(ready);
        clearButton.setEnabled(ready && adapter.getCount() > 0);
        exportButton.setEnabled(ready && adapter.getCount() > 0);
    }

    private void load(boolean clear) {
        if (loading) {
            return;
        }
        loading = true;
        updateButtons();
        if (adapter.getCount() == 0) {
            emptyMessage.setText(R.string.logs_loading);
        }
        disk.execute(() -> {
            List<LogStore.Entry> data;
            try {
                LogStore store = LogStore.get(getApplicationContext());
                if (clear) {
                    store.clear();
                }
                data = store.latest();
            } catch (RuntimeException unavailable) {
                data = null;
            }
            List<LogStore.Entry> result = data;
            runOnUiThread(() -> show(result));
        });
    }

    private void show(List<LogStore.Entry> result) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        loading = false;
        if (result == null) {
            emptyMessage.setText(R.string.logs_read_failed);
            if (adapter.getCount() > 0) {
                Toast.makeText(this, R.string.logs_read_failed, Toast.LENGTH_SHORT).show();
            }
        } else {
            emptyMessage.setText(R.string.logs_empty);
            adapter.entries = result;
            adapter.notifyDataSetChanged();
        }
        updateButtons();
    }

    private final class LogAdapter extends BaseAdapter {
        private List<LogStore.Entry> entries = List.of();

        @Override
        public int getCount() {
            return entries.size();
        }

        @Override
        public LogStore.Entry getItem(int position) {
            return entries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            if (convertView instanceof LinearLayout existing) {
                row = existing;
            } else {
                row = ui.card();
                ui.append(row, ui.text(16, R.color.module_text, true), 0);
                ui.append(row, ui.text(14, R.color.module_secondary, false), 5);
                ui.append(row, ui.text(14, R.color.module_text, false), 8);
                ui.append(row, ui.text(13, R.color.module_secondary, false), 6);
            }
            LogStore.Entry entry = getItem(position);
            ((TextView) row.getChildAt(0)).setText(eventLabel(entry.event()));
            ((TextView) row.getChildAt(1)).setText(description(entry));
            ((TextView) row.getChildAt(2)).setText(callerText(entry));
            String date = dateFormat.format(new Date(entry.timestamp()));
            ((TextView) row.getChildAt(3)).setText(getString(R.string.logs_entry_meta, getString(sourceLabel(entry)), date));
            return row;
        }
    }

    private int sourceLabel(LogStore.Entry entry) {
        return PickerLog.PHOTOS.equals(entry.source()) ? R.string.logs_source_photo : R.string.logs_source_file;
    }

    private String details(LogStore.Entry entry) {
        String detail = entry.detail();
        String text = getString(R.string.logs_detail_body,
                getString(eventLabel(entry.event())), getString(description(entry)), callerText(entry),
                getString(sourceLabel(entry)), entry.source(), Instant.ofEpochMilli(entry.timestamp()).toString(),
                entry.event().name());
        if (detail != null) {
            int field = switch (entry.event()) {
                case FORWARDED -> R.string.logs_detail_target;
                case SKIPPED_REQUEST -> R.string.logs_detail_skip_code;
                default -> R.string.logs_detail_exception;
            };
            text += "\n" + getString(field, detail);
        }
        return entry.trace() == null
                ? text + "\n\n" + getString(R.string.logs_trace_missing)
                : text + "\n\n" + getString(R.string.logs_trace_title) + "\n" + entry.trace();
    }

    private int description(LogStore.Entry entry) {
        return switch (entry.event()) {
            case FORWARDED -> R.string.logs_desc_forwarded;
            case SKIPPED_REQUEST -> switch (entry.detail() == null ? "" : entry.detail()) {
                case "PICKER_FINISHING" -> R.string.logs_desc_picker_finishing;
                case "NO_RESULT_RECEIVER" -> R.string.logs_desc_no_receiver;
                case "MISSING_REQUEST" -> R.string.logs_desc_missing_request;
                case "INTENT_SELECTOR" -> R.string.logs_desc_selector;
                case "NEW_TASK" -> R.string.logs_desc_new_task;
                case "UNSUPPORTED_ACTION" -> R.string.logs_desc_unsupported_action;
                case "MEDIA_PERMISSION" -> R.string.logs_desc_media_permission;
                case "RESTORED_ACTIVITY" -> R.string.logs_desc_restored_activity;
                default -> R.string.logs_desc_skipped;
            };
            case NO_DOCUMENTS_UI -> R.string.logs_desc_documents_missing;
            case RESOLVE_FAILED -> R.string.logs_desc_resolve_failed;
            case INITIALIZE_FAILED -> R.string.logs_desc_initialize_failed;
            case SOURCE_FINISHING -> R.string.logs_desc_source_finishing;
            case LAUNCH_FAILED -> R.string.logs_desc_launch_failed;
            case CLOSE_FAILED -> R.string.logs_desc_close_failed;
        };
    }

    private String callerText(LogStore.Entry entry) {
        String packageName = entry.callerPackage();
        if (packageName == null) {
            return getString(R.string.logs_caller, getString(R.string.logs_unknown_app));
        }
        String label = entry.callerLabel();
        String app = label == null || label.equals(packageName)
                ? packageName : getString(R.string.logs_app_with_package, label, packageName);
        return getString(R.string.logs_caller, app);
    }

    private static int eventLabel(PickerLog.Event event) {
        return switch (event) {
            case FORWARDED -> R.string.logs_forwarded;
            case SKIPPED_REQUEST -> R.string.logs_skipped;
            case NO_DOCUMENTS_UI -> R.string.logs_documents_missing;
            case RESOLVE_FAILED -> R.string.logs_resolve_failed;
            case INITIALIZE_FAILED -> R.string.logs_initialize_failed;
            case SOURCE_FINISHING -> R.string.logs_source_finishing;
            case LAUNCH_FAILED -> R.string.logs_launch_failed;
            case CLOSE_FAILED -> R.string.logs_close_failed;
        };
    }
}
