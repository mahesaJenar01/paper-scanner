package com.mahesajenar.paperscanner;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

final class ScanFiles {
    static final int MAX_PAGES = 50;
    private static final int MAX_IMAGE_EDGE = 2400;

    private final Context context;
    private final File directory;
    private final AtomicFile order;

    ScanFiles(Context context) {
        this.context = context.getApplicationContext();
        directory = new File(context.getFilesDir(), "draft");
        order = new AtomicFile(new File(directory, "pages.json"));
    }

    List<String> loadPages() throws IOException {
        List<String> pages = new ArrayList<>();
        if (!order.getBaseFile().exists() && !new File(directory, "pages.json.bak").exists()) {
            return pages;
        }
        try {
            JSONArray ids = new JSONArray(new String(order.readFully(), StandardCharsets.UTF_8));
            for (int index = 0; index < ids.length(); index++) {
                String id = ids.getString(index);
                if (id.matches("[0-9a-f-]{36}") && page(id).isFile()) {
                    pages.add(id);
                }
            }
        } catch (JSONException error) {
            throw new IOException("The draft could not be read.", error);
        }
        return pages;
    }

    void savePages(List<String> pages) throws IOException {
        ensureDirectory();
        FileOutputStream stream = order.startWrite();
        try {
            stream.write(new JSONArray(pages).toString().getBytes(StandardCharsets.UTF_8));
            order.finishWrite(stream);
        } catch (IOException | RuntimeException error) {
            order.failWrite(stream);
            throw error;
        }
        HashSet<String> retained = new HashSet<>(pages);
        File[] photos = directory.listFiles((folder, name) -> name.endsWith(".jpg"));
        if (photos != null) {
            for (File photo : photos) {
                String name = photo.getName();
                if (!retained.contains(name.substring(0, name.length() - 4))) {
                    photo.delete();
                }
            }
        }
    }

    String importImage(Uri uri) throws IOException {
        String id = UUID.randomUUID().toString();
        Bitmap bitmap = ImageDecoder.decodeBitmap(
                ImageDecoder.createSource(context.getContentResolver(), uri),
                (decoder, info, source) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                    int width = info.getSize().getWidth();
                    int height = info.getSize().getHeight();
                    double scale = Math.min(1.0, (double) MAX_IMAGE_EDGE / Math.max(width, height));
                    decoder.setTargetSize(Math.max(1, (int) (width * scale)),
                            Math.max(1, (int) (height * scale)));
                });
        try {
            if (bitmap.hasAlpha()) {
                Bitmap opaque = Bitmap.createBitmap(bitmap.getWidth(), bitmap.getHeight(), Bitmap.Config.ARGB_8888);
                try {
                    Canvas canvas = new Canvas(opaque);
                    canvas.drawColor(Color.WHITE);
                    canvas.drawBitmap(bitmap, null, new RectF(0, 0, opaque.getWidth(), opaque.getHeight()), null);
                    writeImage(id, opaque);
                } finally {
                    opaque.recycle();
                }
            } else {
                writeImage(id, bitmap);
            }
        } finally {
            bitmap.recycle();
        }
        return id;
    }

    Bitmap readImage(String id, boolean thumbnail) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = thumbnail ? 8 : 1;
        Bitmap result = BitmapFactory.decodeFile(page(id).getPath(), options);
        if (result == null) {
            throw new IOException("A page image could not be opened.");
        }
        return result;
    }

    void editImage(String id, float[] corners, int turns, boolean grayscale) throws IOException {
        Bitmap source = readImage(id, false);
        Bitmap edited = null;
        try {
            float[] points = corners.clone();
            for (int index = 0; index < points.length; index += 2) {
                points[index] *= source.getWidth();
                points[index + 1] *= source.getHeight();
            }
            int width = dimension(points, 0, 2, 6, 4);
            int height = dimension(points, 0, 6, 2, 4);
            edited = Bitmap.createBitmap(turns % 2 == 0 ? width : height,
                    turns % 2 == 0 ? height : width, Bitmap.Config.ARGB_8888);
            Matrix transform = new Matrix();
            if (!transform.setPolyToPoly(points, 0,
                    new float[]{0, 0, width, 0, width, height, 0, height}, 0, 4)) {
                throw new IOException("Adjust the corners to form a four-sided page.");
            }
            transform.postTranslate(-width / 2f, -height / 2f);
            transform.postRotate(turns * 90f);
            transform.postTranslate(edited.getWidth() / 2f, edited.getHeight() / 2f);
            Canvas canvas = new Canvas(edited);
            canvas.drawColor(Color.WHITE);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            if (grayscale) {
                ColorMatrix colors = new ColorMatrix();
                colors.setSaturation(0);
                paint.setColorFilter(new ColorMatrixColorFilter(colors));
            }
            canvas.drawBitmap(source, transform, paint);
            writeImage(id, edited);
        } finally {
            source.recycle();
            if (edited != null) {
                edited.recycle();
            }
        }
    }

    void writePdf(List<String> pages, File destination) throws IOException {
        // Keep just one decoded image at a time as the PDF grows.
        PdfDocument document = new PdfDocument();
        try {
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            for (int index = 0; index < pages.size(); index++) {
                Bitmap image = readImage(pages.get(index), false);
                try {
                    boolean landscape = image.getWidth() > image.getHeight();
                    int width = landscape ? 842 : 595;
                    int height = landscape ? 595 : 842;
                    float scale = Math.min((float) width / image.getWidth(),
                            (float) height / image.getHeight());
                    float horizontal = (width - image.getWidth() * scale) / 2;
                    float vertical = (height - image.getHeight() * scale) / 2;
                    RectF bounds = new RectF(horizontal, vertical, width - horizontal, height - vertical);
                    PdfDocument.Page page = document.startPage(
                            new PdfDocument.PageInfo.Builder(width, height, index + 1).create());
                    page.getCanvas().drawColor(Color.WHITE);
                    page.getCanvas().drawBitmap(image, null, bounds, paint);
                    document.finishPage(page);
                } finally {
                    image.recycle();
                }
            }
            try (OutputStream output = new FileOutputStream(destination)) {
                document.writeTo(output);
            }
        } finally {
            document.close();
        }
    }

    private int dimension(float[] points, int first, int second, int third, int fourth) {
        double side = Math.max(Math.hypot(points[first] - points[second],
                        points[first + 1] - points[second + 1]),
                Math.hypot(points[third] - points[fourth], points[third + 1] - points[fourth + 1]));
        return Math.max(1, Math.min(MAX_IMAGE_EDGE, (int) Math.round(side)));
    }

    private File page(String id) {
        return new File(directory, id + ".jpg");
    }

    private void ensureDirectory() throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("The scan folder could not be created.");
        }
    }

    private void writeImage(String id, Bitmap bitmap) throws IOException {
        ensureDirectory();
        AtomicFile file = new AtomicFile(page(id));
        FileOutputStream stream = file.startWrite();
        try {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)) {
                throw new IOException("A page image could not be saved.");
            }
            file.finishWrite(stream);
        } catch (IOException | RuntimeException error) {
            file.failWrite(stream);
            throw error;
        }
    }
}
