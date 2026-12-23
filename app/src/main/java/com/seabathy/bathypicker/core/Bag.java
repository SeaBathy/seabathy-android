package com.seabathy.bathypicker.core;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Surveys published as Bathymetric Attributed Grids (BAG), such as WA's Department of Transport's
 * seabed LiDAR and harbour soundings. A BAG is an HDF5 file, but in every file listed the depths
 * are one plain block: little-endian float32, no compression, row after row from the south, at an
 * offset the survey list gives. So the part of a survey in a box is read with byte ranges and
 * saved as a small GeoTIFF, which the Builder then reads like any other survey file.
 *
 * The list also gives the file's size. A file of any other size has been published again and may
 * be laid out differently, so it is left out instead of read as depths.
 */
final class Bag {
    private Bag() {}

    /** The files' folder on the department's public server. */
    static final String HOST = "https://gis.transport.wa.gov.au/transport-wa-public/bathymetry/rasters/";
    /** What a BAG holds where there is no depth. */
    static final float NODATA = 1_000_000f;
    /** Cells added round the box, so the resampling has neighbours at its edge. */
    static final int MARGIN = 4;
    /** Bytes worth reading and throwing away rather than asking again: rows closer than this come in one request. */
    static final int GAP_BYTES = 12_000;
    /** The most asked for in one request. */
    static final int REQUEST_BYTES = 2 << 20;

    /** Where a file's depths are: its grid, south row first, and the middle of its south-west cell. */
    static final class Layout {
        int width, height;
        long offset;
        double x0, y0, cell;

        boolean valid(long bytes) {
            return width > 0 && height > 0 && width <= 200_000 && height <= 200_000 && offset > 0 && cell >= 0.05 && cell <= 1000
                    && x0 > 0 && y0 > 0 && offset + 4L * width * height <= bytes;
        }
    }

    /** The cells of a file to read for a box: columns c0.. and rows r0.. (from the south), every step-th one. */
    static final class Window {
        int c0, r0, cols, rows, step;

        long cells() {
            return (long) cols * rows;
        }
    }

    /** Null when the box misses the file. Every step-th cell is read when the build is coarser than the survey. */
    static Window window(Surveys.SFile f, double[] box, double outResM) {
        Layout b = f.bag;
        double w = Double.MAX_VALUE, s = Double.MAX_VALUE, e = -Double.MAX_VALUE, n = -Double.MAX_VALUE;
        double[] p = new double[2];
        // A box in degrees is slightly turned and curved in the file's grid: its edges, not only its corners.
        for (int i = 0; i <= 8; i++) {
            double lon = box[0] + (box[2] - box[0]) * i / 8, lat = box[1] + (box[3] - box[1]) * i / 8;
            double[][] edge = {{lon, box[1]}, {lon, box[3]}, {box[0], lat}, {box[2], lat}};
            for (double[] q : edge) {
                f.proj.forward(q[0], q[1], p);
                w = Math.min(w, p[0]);
                e = Math.max(e, p[0]);
                s = Math.min(s, p[1]);
                n = Math.max(n, p[1]);
            }
        }
        Window out = new Window();
        out.step = Math.max(1, (int) Math.floor(outResM / b.cell + 1e-6));
        int pad = MARGIN * out.step;
        long c0 = (long) Math.floor((w - b.x0) / b.cell) - pad, c1 = (long) Math.ceil((e - b.x0) / b.cell) + pad;
        long r0 = (long) Math.floor((s - b.y0) / b.cell) - pad, r1 = (long) Math.ceil((n - b.y0) / b.cell) + pad;
        c0 = Math.max(0, c0);
        r0 = Math.max(0, r0);
        c1 = Math.min(b.width - 1, c1);
        r1 = Math.min(b.height - 1, r1);
        if (c1 < c0 || r1 < r0) return null;
        out.c0 = (int) c0;
        out.r0 = (int) r0;
        out.cols = (int) ((c1 - c0) / out.step) + 1;
        out.rows = (int) ((r1 - r0) / out.step) + 1;
        return out;
    }

    /** Bytes of one row that are read: from the first cell wanted to the last. */
    private static int span(Window w) {
        return ((w.cols - 1) * w.step + 1) * 4;
    }

    /** Rows that come in one request: 1, or as many as fit when the bytes between them are few. */
    static int rowsPerRequest(Layout b, Window w) {
        long pitch = 4L * b.width * w.step;
        if (pitch - span(w) > GAP_BYTES) return 1;
        return (int) Math.max(1, Math.min(w.rows, REQUEST_BYTES / pitch));
    }

    /** Bytes downloaded for a box at outResM. */
    static double readBytes(Surveys.Survey s, double[] box, double outResM) {
        double total = 0;
        for (Surveys.SFile f : s.files) {
            Window w = window(f, box, outResM);
            if (w == null) continue;
            int per = rowsPerRequest(f.bag, w);
            long pitch = 4L * f.bag.width * w.step;
            total += per == 1 ? (double) span(w) * w.rows : (double) pitch * w.rows;
        }
        return total;
    }

    /** One request: rows first.. (counted from the south in the window), and where its bytes are. */
    static final class Part {
        int first, rows;
        long offset;
        int length;
    }

    static List<Part> parts(Layout b, Window w) {
        int per = rowsPerRequest(b, w), span = span(w);
        long pitch = 4L * b.width * w.step;
        List<Part> out = new ArrayList<>();
        for (int r = 0; r < w.rows; r += per) {
            Part p = new Part();
            p.first = r;
            p.rows = Math.min(per, w.rows - r);
            p.offset = b.offset + 4L * ((long) (w.r0 + r * w.step) * b.width + w.c0);
            p.length = (int) (pitch * (p.rows - 1) + span);
            out.add(p);
        }
        return out;
    }

    /** The file is still the size in the list. */
    static void checkSize(Surveys.SFile f, Http.Cancel cancel) throws IOException {
        if (Http.rangeUpTo(f.url, f.bytes - 1, 2, cancel).length != 1) {
            throw new IOException("it has been published again since this list was made");
        }
    }

    /**
     * Copies the box's part of a survey file into out, its rows read on the pool, and returns the
     * copy as a survey file; null when the box misses it. tick runs about twice a second while it
     * waits. Never call it from the pool's own threads. Whatever fails, out is gone when it returns.
     */
    static Surveys.SFile save(Surveys.SFile f, double[] box, double outResM, File out, ExecutorService pool, Http.Cancel cancel,
                              AtomicLong counter, Runnable tick) throws IOException {
        Window w = window(f, box, outResM);
        if (w == null) return null;
        AtomicBoolean stop = new AtomicBoolean();
        Http.Cancel c = () -> stop.get() || cancel.cancelled();
        List<Future<?>> parts = new ArrayList<>();
        boolean ok = false;
        try {
            tick.run();
            checkSize(f, c);
            long data = begin(f, w, out);
            for (Part p : parts(f.bag, w)) {
                parts.add(pool.submit(() -> {
                    c.check();
                    copy(f, w, p, out, data, c, counter);
                    return null;
                }));
            }
            for (Future<?> p : parts) {
                while (true) {
                    try {
                        p.get(500, TimeUnit.MILLISECONDS);
                        break;
                    } catch (TimeoutException e) {
                        cancel.check();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("Cancelled");
                    } catch (ExecutionException e) {
                        Throwable why = e.getCause();
                        throw why instanceof IOException ? (IOException) why : new IOException(String.valueOf(why), why);
                    }
                    tick.run();
                }
            }
            Surveys.SFile copy = new Surveys.SFile();
            copy.url = out.toURI().toString();
            copy.crs = f.crs;
            copy.proj = f.proj;
            copy.bbox = f.bbox;
            copy.cells = f.cells;
            copy.tiled = true;
            copy.bytes = out.length();
            ok = true;
            return copy;
        } finally {
            if (!ok) {
                // Its other rows end first (each checks stop before it writes), so none makes the file again.
                stop.set(true);
                for (Future<?> p : parts) {
                    try {
                        p.get(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    } catch (ExecutionException | TimeoutException | RuntimeException e) {
                        // Stopped, as asked.
                    }
                }
                out.delete();
            }
        }
    }

    /** Reads one part and writes its rows into the GeoTIFF started by {@link #begin}. Thread-safe. */
    static void copy(Surveys.SFile f, Window w, Part p, File out, long data, Http.Cancel cancel, AtomicLong counter) throws IOException {
        byte[] in = Http.range(f.url, p.offset, p.length, cancel);
        if (counter != null) counter.addAndGet(in.length);
        ByteBuffer src = ByteBuffer.wrap(in).order(ByteOrder.LITTLE_ENDIAN);
        long pitch = 4L * f.bag.width * w.step;
        // North row first in the GeoTIFF, so a run of rows is written in one go from its northern end.
        ByteBuffer dst = ByteBuffer.allocate(4 * w.cols * p.rows).order(ByteOrder.LITTLE_ENDIAN);
        for (int r = p.rows - 1; r >= 0; r--) {
            int at = (int) (pitch * r);
            for (int c = 0; c < w.cols; c++) dst.putFloat(src.getFloat(at + 4 * c * w.step));
        }
        long row = w.rows - (long) p.first - p.rows;
        if (cancel != null) cancel.check();
        try (RandomAccessFile raf = new RandomAccessFile(out, "rw")) {
            raf.seek(data + 4L * w.cols * row);
            raf.write(dst.array());
        }
    }

    /**
     * Starts an uncompressed GeoTIFF for the window, one row to a strip, and returns where its
     * depths go. The file is made full length at once, so the rows can arrive in any order.
     */
    static long begin(Surveys.SFile f, Window w, File out) throws IOException {
        int epsg = Integer.parseInt(f.crs.substring("EPSG:".length()));
        Layout b = f.bag;
        double cell = b.cell * w.step;
        // The outer corner of the north-west cell: cells are given by their middles.
        double west = b.x0 + w.c0 * b.cell - cell / 2;
        double north = b.y0 + (w.r0 + (double) (w.rows - 1) * w.step) * b.cell + cell / 2;
        byte[] nodata = "1000000\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        int tags = 14, ifd = 8, extra = ifd + 2 + tags * 12 + 4;
        int scaleAt = extra, tieAt = scaleAt + 24, keysAt = tieAt + 48, nodataAt = keysAt + 32;
        int offsetsAt = nodataAt + nodata.length, countsAt = offsetsAt + 4 * w.rows;
        long data = countsAt + 4L * w.rows;
        long end = data + 4L * w.cells();
        if (end > 0xFFFFFFFFL) throw new IOException("too much of it is in this box");
        ByteBuffer h = ByteBuffer.allocate((int) data).order(ByteOrder.LITTLE_ENDIAN);
        h.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(ifd).putShort((short) tags);
        tag(h, 256, 4, 1, w.cols);
        tag(h, 257, 4, 1, w.rows);
        tag(h, 258, 3, 1, 32);
        tag(h, 259, 3, 1, 1);
        tag(h, 262, 3, 1, 1);
        // A single row's offset and count are kept in the tag itself, as TIFF asks.
        tag(h, 273, 4, w.rows, w.rows == 1 ? (int) data : offsetsAt);
        tag(h, 277, 3, 1, 1);
        tag(h, 278, 4, 1, 1);
        tag(h, 279, 4, w.rows, w.rows == 1 ? 4 * w.cols : countsAt);
        tag(h, 339, 3, 1, 3);
        tag(h, 33550, 12, 3, scaleAt);
        tag(h, 33922, 12, 6, tieAt);
        tag(h, 34735, 3, 16, keysAt);
        tag(h, 42113, 2, nodata.length, nodataAt);
        h.putInt(0);
        h.putDouble(cell).putDouble(cell).putDouble(0);
        h.putDouble(0).putDouble(0).putDouble(0).putDouble(west).putDouble(north).putDouble(0);
        for (int k : new int[]{1, 1, 0, 3, 1024, 0, 1, 1, 1025, 0, 1, 1, 3072, 0, 1, epsg}) h.putShort((short) k);
        h.put(nodata);
        for (int r = 0; r < w.rows; r++) h.putInt((int) (data + 4L * w.cols * r));
        for (int r = 0; r < w.rows; r++) h.putInt(4 * w.cols);
        try (RandomAccessFile raf = new RandomAccessFile(out, "rw")) {
            raf.setLength(end);
            raf.write(h.array());
        }
        return data;
    }

    private static void tag(ByteBuffer h, int id, int type, int count, int value) {
        h.putShort((short) id).putShort((short) type).putInt(count);
        if (type == 3 && count == 1) h.putShort((short) value).putShort((short) 0);
        else h.putInt(value);
    }
}
