package com.mahesajenar.paperscanner;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.FileProvider;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends ComponentActivity {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    private final ArrayList<String> pages = new ArrayList<>();
    private final ActivityResultLauncher<Intent> cameraResult = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), this::onPhotoCaptured);
    private final ActivityResultLauncher<Intent> importResult = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), this::onPhotosSelected);
    private final ActivityResultLauncher<Intent> saveResult = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), this::onDestinationSelected);
    private final OnBackPressedCallback editorBack = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            leaveEditor();
        }
    };
    private ScanFiles scans;
    private LinearLayout root;
    private CropView cropView;
    private String editing;
    private String resumeEditor;
    private float[] resumeCorners;
    private int resumeTurns;
    private boolean resumeGrayscale;
    private String capturedFile;
    private String pendingPdf;
    private Uri savedPdf;
    private boolean loaded;
    private boolean busy;
    private int pendingOperations;
    private String message;
    private int surface;
    private int ink;
    private int muted;
    private int container;
    private int primary;
    private int onPrimary;
    private int error;
    private boolean messageIsError;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getOnBackPressedDispatcher().addCallback(this, editorBack);
        scans = new ScanFiles(this);
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        surface = dark ? 0xFF101916 : 0xFFF3F8F6;
        ink = dark ? 0xFFE0EDEA : 0xFF142923;
        muted = dark ? 0xFFB1C5BE : 0xFF465D55;
        container = dark ? 0xFF21342D : 0xFFE0EDE7;
        primary = dark ? 0xFF91DDCD : 0xFF156359;
        onPrimary = dark ? 0xFF00382E : 0xFFFFFFFF;
        error = dark ? 0xFFFFB4AB : 0xFF9F281E;
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        if (state != null) {
            capturedFile = state.getString("capture");
            pendingPdf = state.getString("pdf");
            resumeEditor = state.getString("editor");
            resumeCorners = state.getFloatArray("corners");
            resumeTurns = state.getInt("turns");
            resumeGrayscale = state.getBoolean("grayscale");
            String shared = state.getString("savedPdf");
            savedPdf = shared == null ? null : Uri.parse(shared);
        }
        loadDraft();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("capture", capturedFile);
        state.putString("pdf", pendingPdf);
        if (!busy) {
            state.putString("editor", editing != null ? editing : resumeEditor);
            state.putFloatArray("corners", cropView != null ? cropView.corners() : resumeCorners);
            state.putInt("turns", cropView != null ? cropView.turns() : resumeTurns);
            state.putBoolean("grayscale", cropView != null ? cropView.grayscale() : resumeGrayscale);
        }
        state.putString("savedPdf", savedPdf == null ? null : savedPdf.toString());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releaseEditor();
    }

    private void leaveEditor() {
        if (editing != null && !busy) {
            releaseEditor();
            renderDraft();
        }
    }

    private void onPhotoCaptured(ActivityResult result) {
        File file = capturedFile == null ? null : new File(capturedFile);
        capturedFile = null;
        if (file == null) {
            return;
        }
        Uri uri = captureUri(file);
        revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (result.getResultCode() == RESULT_OK && file.length() > 0) {
            importPhotos(Collections.singletonList(uri), file);
        } else {
            file.delete();
            if (result.getResultCode() == RESULT_OK) {
                showMessage("The camera did not return a photo. Try taking it again.", true);
            }
        }
    }

    private void onPhotosSelected(ActivityResult result) {
        Intent data = result.getData();
        if (result.getResultCode() == RESULT_OK && data != null) {
            LinkedHashSet<Uri> unique = new LinkedHashSet<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int index = 0; index < clip.getItemCount(); index++) {
                    Uri uri = clip.getItemAt(index).getUri();
                    if (uri != null) {
                        unique.add(uri);
                    }
                }
            } else if (data.getData() != null) {
                unique.add(data.getData());
            }
            if (!unique.isEmpty()) {
                importPhotos(new ArrayList<>(unique), null);
            }
        }
    }

    private void onDestinationSelected(ActivityResult result) {
        Intent data = result.getData();
        File pdf = pendingPdf == null ? null : new File(pendingPdf);
        pendingPdf = null;
        if (pdf == null) {
            return;
        }
        if (result.getResultCode() == RESULT_OK && data != null && data.getData() != null) {
            savePdf(pdf, data.getData());
        } else {
            pdf.delete();
        }
    }

    private void loadDraft() {
        startWork("Opening draft…", "Could not open the draft. Try again.", scans::loadPages, result -> {
            pages.clear();
            pages.addAll(result);
            loaded = true;
            String previous = resumeEditor;
            resumeEditor = null;
            if (previous != null && pages.contains(previous)) {
                openEditor(previous, resumeCorners, resumeTurns, resumeGrayscale);
            } else {
                renderDraft();
            }
        });
    }

    private void capture() {
        File file = null;
        try {
            File directory = new File(getCacheDir(), "captures");
            Files.createDirectories(directory.toPath());
            file = File.createTempFile("capture-", ".jpg", directory);
            Uri uri = captureUri(file);
            Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            camera.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            camera.setClipData(ClipData.newRawUri("Scan photo", uri));
            camera.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            capturedFile = file.getAbsolutePath();
            cameraResult.launch(camera);
        } catch (ActivityNotFoundException | SecurityException | IOException failure) {
            capturedFile = null;
            if (file != null) {
                file.delete();
            }
            showMessage("Could not open the camera. You can import a photo instead.", true);
        }
    }

    private Uri captureUri(File file) {
        return FileProvider.getUriForFile(this, getPackageName() + ".captures", file);
    }

    private void choosePhotos() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("image/*");
        picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            importResult.launch(picker);
        } catch (ActivityNotFoundException failure) {
            showMessage("No photo picker is available on this device.", true);
        }
    }

    private void importPhotos(List<Uri> photos, File capture) {
        // Activity results can arrive before the initial draft load finishes after process recreation.
        startWork("Adding pages…", "Could not add the photos. Try opening them again.", () -> {
            List<String> updated = scans.loadPages();
            int firstNew = updated.size();
            int skipped = 0;
            for (Uri photo : photos) {
                if (updated.size() >= ScanFiles.MAX_PAGES) {
                    skipped++;
                    continue;
                }
                try {
                    updated.add(scans.importImage(photo));
                } catch (IOException | RuntimeException failure) {
                    Log.w("PaperScanner", "Unable to import a page", failure);
                    skipped++;
                }
            }
            try {
                if (updated.size() > firstNew) {
                    scans.savePages(updated);
                }
                return new ImportResult(updated, firstNew, skipped);
            } finally {
                if (capture != null) {
                    capture.delete();
                }
            }
        }, result -> {
            pages.clear();
            pages.addAll(result.pages);
            loaded = true;
            int added = pages.size() - result.firstNew;
            if (added == 1 && result.skipped == 0) {
                openEditor(pages.get(result.firstNew), null, 0, false);
            } else if (result.skipped > 0) {
                String feedback = added == 0 ? "No photos were added." : "Added " + pageCount(added) + ".";
                showMessage(feedback + " Check that the photos open and the draft has fewer than 50 pages.", true);
            } else {
                showMessage("Added " + pageCount(added) + ".", false);
            }
        });
    }

    private void openEditor(String id, float[] corners, int turns, boolean grayscale) {
        startWork("Opening page…", "Could not open this page.", () -> scans.readImage(id, false), bitmap -> {
            editing = id;
            cropView = new CropView(this, bitmap, corners, turns, grayscale);
            renderEditor();
        });
    }

    private void applyEditor() {
        if (!cropView.validCrop()) {
            showMessage("Adjust the handles to form four separate corners.", true);
            return;
        }
        String id = editing;
        float[] corners = cropView.corners();
        int turns = cropView.turns();
        boolean grayscale = cropView.grayscale();
        if (turns == 0 && !grayscale && java.util.Arrays.equals(corners,
                new float[]{0, 0, 1, 0, 1, 1, 0, 1})) {
            releaseEditor();
            renderDraft();
            return;
        }
        startWork("Saving page…", "Could not save the edit. Try again.", () -> {
            scans.editImage(id, corners, turns, grayscale);
            return null;
        }, result -> {
            releaseEditor();
            renderDraft();
        });
    }

    private void releaseEditor() {
        editing = null;
        cropView = null;
    }

    private void pageActions(int index) {
        ArrayList<String> options = new ArrayList<>();
        options.add("Edit page");
        if (index > 0) {
            options.add("Move up");
        }
        if (index + 1 < pages.size()) {
            options.add("Move down");
        }
        options.add("Remove page");
        new AlertDialog.Builder(this).setTitle("Page " + (index + 1))
                .setItems(options.toArray(new String[0]), (dialog, selected) -> {
                    String option = options.get(selected);
                    if (option.equals("Edit page")) {
                        openEditor(pages.get(index), null, 0, false);
                    } else if (option.equals("Remove page")) {
                        new AlertDialog.Builder(this).setTitle("Remove page " + (index + 1) + "?")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Remove", (confirm, button) -> changeOrder(index, 0))
                                .show();
                    } else {
                        changeOrder(index, option.equals("Move up") ? -1 : 1);
                    }
                }).show();
    }

    private void changeOrder(int index, int offset) {
        ArrayList<String> updated = new ArrayList<>(pages);
        if (offset == 0) {
            updated.remove(index);
        } else {
            Collections.swap(updated, index, index + offset);
        }
        updateDraft(updated);
    }

    private void updateDraft(ArrayList<String> updated) {
        startWork("Updating pages…", "Could not update the draft. Try again.", () -> {
            scans.savePages(updated);
            return updated;
        }, result -> {
            pages.clear();
            pages.addAll(result);
            renderDraft();
        });
    }

    private void newScan() {
        new AlertDialog.Builder(this).setTitle("Start a new scan?")
                .setMessage("This clears the current draft. Your saved PDF stays where you saved it.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("New scan", (dialog, button) -> updateDraft(new ArrayList<>()))
                .show();
    }

    private void createPdf() {
        List<String> snapshot = new ArrayList<>(pages);
        startWork("Creating PDF…", "Could not create the PDF. Check available storage and try again.", () -> {
            File file = File.createTempFile("scan-", ".pdf", getCacheDir());
            try {
                scans.writePdf(snapshot, file);
                return file;
            } catch (IOException | RuntimeException failure) {
                file.delete();
                throw failure;
            }
        }, file -> {
            pendingPdf = file.getAbsolutePath();
            Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            picker.setType("application/pdf");
            String now = new SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.ROOT).format(new Date());
            picker.putExtra(Intent.EXTRA_TITLE, "Scan " + now + ".pdf");
            try {
                renderDraft();
                saveResult.launch(picker);
            } catch (ActivityNotFoundException failure) {
                pendingPdf = null;
                file.delete();
                showMessage("No file picker is available to save the PDF.", true);
            }
        });
    }

    private void savePdf(File pdf, Uri destination) {
        startWork("Saving PDF…", "Could not save the PDF. Try choosing a different folder.", () -> {
            try (OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                if (output == null) {
                    throw new IOException("The destination could not be opened.");
                }
                Files.copy(pdf.toPath(), output);
            } catch (IOException | RuntimeException failure) {
                try {
                    DocumentsContract.deleteDocument(getContentResolver(), destination);
                } catch (Exception cleanupFailure) {
                    Log.w("PaperScanner", "Unable to remove incomplete export", cleanupFailure);
                }
                throw failure;
            } finally {
                pdf.delete();
            }
            return destination;
        }, result -> {
            savedPdf = result;
            showMessage("PDF saved.", false);
        });
    }

    private void sharePdf() {
        Intent send = new Intent(Intent.ACTION_SEND).setType("application/pdf");
        send.putExtra(Intent.EXTRA_STREAM, savedPdf);
        send.setClipData(ClipData.newRawUri("Scanned PDF", savedPdf));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "Share PDF"));
    }

    private void renderDraft() {
        beginScreen();
        addTitle("Paper Scanner");
        if (busy) {
            addProgress();
            return;
        }
        if (!loaded) {
            addMessage(root);
            root.addView(button("Try again", true, this::loadDraft));
            return;
        }

        if (pages.isEmpty()) {
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            LinearLayout empty = column();
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(12), dp(16), dp(12));
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_scanner);
            empty.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(52)));
            TextView title = text("Start a scan", 24, ink, true);
            title.setGravity(Gravity.CENTER);
            addWithMargin(empty, title, 16);
            TextView help = text("Scan a document or import photos to create a PDF.", 16, muted, false);
            help.setGravity(Gravity.CENTER);
            addWithMargin(empty, help, 6);
            scroll.addView(empty);
            root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            addWithMargin(root, text(pageCount(pages.size()), 15, muted, false), 4);
            ListView list = new ListView(this);
            list.setAdapter(new PagesAdapter());
            list.setDivider(null);
            list.setOnItemClickListener((parent, view, index, id) -> pageActions(index));
            LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(-1, 0, 1);
            listParams.topMargin = dp(12);
            root.addView(list, listParams);
        }

        addMessage(root);
        if (savedPdf != null) {
            Button share = button("Share PDF", false, this::sharePdf);
            addWithMargin(root, pages.isEmpty() ? share
                    : buttonRow(share, button("New scan", false, this::newScan)), 8);
        }
        if (pages.size() < ScanFiles.MAX_PAGES) {
            addWithMargin(root, buttonRow(
                    button(pages.isEmpty() ? "Scan paper" : "Scan page", pages.isEmpty(), this::capture),
                    button("Import photos", false, this::choosePhotos)), 8);
        }
        if (!pages.isEmpty()) {
            addWithMargin(root, button("Save PDF", true, this::createPdf), 8);
        }
    }

    private void renderEditor() {
        beginScreen();
        addTitle("Edit page " + (pages.indexOf(editing) + 1));
        addWithMargin(root, text("Drag the corners to fit the paper.", 15, muted, false), 4);
        root.addView(cropView, new LinearLayout.LayoutParams(-1, 0, 1));
        addMessage(root);
        Button filter = button(cropView.grayscale() ? "Use color" : "Grayscale", false, () -> {});
        filter.setOnClickListener(view -> {
            cropView.toggleGrayscale();
            filter.setText(cropView.grayscale() ? "Use color" : "Grayscale");
        });
        addWithMargin(root, buttonRow(button("Rotate", false, cropView::rotate), filter), 8);
        addWithMargin(root, buttonRow(button("Cancel", false, this::leaveEditor),
                button("Apply", true, this::applyEditor)), 8);
    }

    private void beginScreen() {
        editorBack.setEnabled(editing != null || busy);
        LinearLayout canvas = column();
        canvas.setBackgroundColor(surface);
        root = column();
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        android.widget.FrameLayout.LayoutParams content = new android.widget.FrameLayout.LayoutParams(
                -1, -1, Gravity.CENTER_HORIZONTAL);
        frame.addView(root, content);
        canvas.addView(frame, new LinearLayout.LayoutParams(-1, -1));
        ViewCompat.setOnApplyWindowInsetsListener(canvas, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            int available = view.getWidth() - bars.left - bars.right;
            if (available > 0) {
                int width = Math.min(available, dp(620));
                if (content.width != width) {
                    content.width = width;
                    root.setLayoutParams(content);
                }
            }
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            root.setPadding(dp(20), dp(12), dp(20), dp(12));
            return insets;
        });
        canvas.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft) {
                ViewCompat.requestApplyInsets(view);
            }
        });
        setContentView(canvas);
        ViewCompat.requestApplyInsets(canvas);
    }

    private void addTitle(String label) {
        TextView title = text(label, 28, ink, true);
        title.setAccessibilityHeading(true);
        root.addView(title);
    }

    private void addProgress() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(primary));
        row.addView(spinner, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView label = text(message, 16, ink, false);
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.leftMargin = dp(12);
        row.addView(label, params);
        addWithMargin(root, row, 20);
    }

    private void addMessage(LinearLayout parent) {
        if (message != null) {
            TextView feedback = text(message, 15, messageIsError ? error : muted, false);
            feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            addWithMargin(parent, feedback, 8);
        }
    }

    private void showMessage(String feedback, boolean failed) {
        message = feedback;
        messageIsError = failed;
        if (cropView != null && cropView.getParent() instanceof ViewGroup) {
            ((ViewGroup) cropView.getParent()).removeView(cropView);
        }
        if (editing != null && !busy) {
            renderEditor();
        } else {
            renderDraft();
        }
    }

    private <T> void startWork(String progress, String failureMessage, Work<T> task, Result<T> result) {
        pendingOperations++;
        busy = true;
        message = progress;
        messageIsError = false;
        renderDraft();
        WORK.execute(() -> {
            try {
                T output = task.run();
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        busy = --pendingOperations > 0;
                        if (!busy) {
                            message = null;
                        }
                        result.accept(output);
                    } else if (output instanceof Bitmap) {
                        ((Bitmap) output).recycle();
                    } else if (output instanceof File) {
                        ((File) output).delete();
                    }
                });
            } catch (IOException | RuntimeException failure) {
                Log.w("PaperScanner", failureMessage, failure);
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        busy = --pendingOperations > 0;
                        if (!busy) {
                            showMessage(failureMessage, true);
                        }
                    }
                });
            }
        });
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color, boolean emphasized) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (emphasized) {
            view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return view;
    }

    private Button button(String title, boolean filled, Runnable action) {
        Button view = new Button(this);
        view.setText(title);
        view.setTextSize(15);
        view.setTextColor(filled ? onPrimary : ink);
        view.setAllCaps(false);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(8), dp(8), dp(8), dp(8));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(filled ? 0x33808080 : 0x22156359),
                shape(filled ? primary : container, 16), null));
        view.setOnClickListener(pressed -> action.run());
        return view;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private LinearLayout buttonRow(Button first, Button second) {
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -1, 1);
        left.rightMargin = dp(8);
        row.addView(first, left);
        row.addView(second, new LinearLayout.LayoutParams(0, -1, 1));
        return row;
    }

    private void addWithMargin(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String pageCount(int size) {
        return getResources().getQuantityString(R.plurals.page_count, size, size);
    }

    private interface Work<T> {
        T run() throws IOException;
    }

    private interface Result<T> {
        void accept(T value);
    }

    private static final class ImportResult {
        final List<String> pages;
        final int firstNew;
        final int skipped;

        ImportResult(List<String> pages, int firstNew, int skipped) {
            this.pages = pages;
            this.firstNew = firstNew;
            this.skipped = skipped;
        }
    }

    private final class PagesAdapter extends BaseAdapter {
        @Override public int getCount() { return pages.size(); }
        @Override public String getItem(int index) { return pages.get(index); }
        @Override public long getItemId(int index) { return index; }

        @Override
        public View getView(int index, View reusable, ViewGroup parent) {
            LinearLayout row;
            if (reusable == null) {
                row = new LinearLayout(MainActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(4), dp(6), dp(4), dp(6));
                ImageView image = new ImageView(MainActivity.this);
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                image.setBackground(shape(container, 8));
                image.setPadding(dp(4), dp(4), dp(4), dp(4));
                row.addView(image, new LinearLayout.LayoutParams(dp(54), dp(62)));
                TextView title = text("", 17, ink, true);
                LinearLayout.LayoutParams label = new LinearLayout.LayoutParams(0, -2, 1);
                label.leftMargin = dp(16);
                row.addView(title, label);
                row.addView(text("Options", 14, primary, false));
            } else {
                row = (LinearLayout) reusable;
            }
            ImageView thumbnail = (ImageView) row.getChildAt(0);
            try {
                thumbnail.setImageBitmap(scans.readImage(getItem(index), true));
            } catch (IOException failure) {
                thumbnail.setImageDrawable(null);
            }
            ((TextView) row.getChildAt(1)).setText(getString(R.string.page_number, index + 1));
            return row;
        }
    }
}
