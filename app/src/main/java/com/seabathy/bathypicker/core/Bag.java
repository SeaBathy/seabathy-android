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
    /** The most rows in one request, so rows without data are passed over in a small file too. */
    static final int REQUEST_ROWS = 32;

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

    /** Bytes downloaded for a box at outResM. */
    static double readBytes(Surveys.Survey s, double[] box, double outResM) {
        double total = 0;
        for (Surveys.SFile f : s.files) {
            Window w = window(f, box, outResM);
            if (w != null) for (Part p : parts(f, w)) total += p.length;
        }
        return total;
    }

    /**
     * Rows first.. (counted from the south in the window) and the columns from..to of them that are
     * read in one request, and where its bytes are. length 0: none of the survey's data is there.
     */
    static final class Part {
        int first, rows, from, to;
        long offset;
        int length;
    }

    /**
     * The requests for a window. Much of a file can be empty (90 % of Exmouth's), so only the
     * columns between the survey's data cells are read; the rest is written as no data.
     */
    static List<Part> parts(Surveys.SFile f, Window w) {
        Layout b = f.bag;
        int[][] data = cells(f);
        long pitch = 4L * b.width * w.step;
        int most = (int) Math.max(1, Math.min(REQUEST_ROWS, REQUEST_BYTES / pitch));
        List<Part> out = new ArrayList<>();
        for (int r = 0; r < w.rows; r += most) {
            Part p = part(b, w, data, r, Math.min(most, w.rows - r));
            // Rows come together only when little lies between them.
            if (p.length == 0 || p.rows == 1 || pitch - 4L * ((long) (p.to - p.from) * w.step + 1) <= GAP_BYTES) out.add(p);
            else for (int k = 0; k < p.rows; k++) out.add(part(b, w, data, r + k, 1));
        }
        return out;
    }

    private static Part part(Layout b, Window w, int[][] data, int first, int rows) {
        Part p = new Part();
        p.first = first;
        p.rows = rows;
        long south = w.r0 + (long) first * w.step, north = w.r0 + (long) (first + rows - 1) * w.step;
        long lo = Long.MAX_VALUE, hi = Long.MIN_VALUE;
        for (int[] c : data) {
            if (c[1] > north || c[3] < south) continue;
            lo = Math.min(lo, c[0]);
            hi = Math.max(hi, c[2]);
        }
        if (lo > hi) return p;
        p.from = (int) Math.max(0, Math.floorDiv(lo - w.c0, (long) w.step));
        p.to = (int) Math.min(w.cols - 1, Math.floorDiv(hi - w.c0, (long) w.step) + 1);
        if (p.from > p.to) return p;
        p.offset = b.offset + 4L * (south * b.width + w.c0 + (long) p.from * w.step);
        p.length = (int) (4L * b.width * w.step * (rows - 1) + 4L * ((long) (p.to - p.from) * w.step + 1));
        return p;
    }

    /**
     * The survey's data cells as columns and rows of the file (west, south, east, north), each
     * grown by its own size: they were found from a thin sample, so what it missed at their edge
     * is still read.
     */
    private static int[][] cells(Surveys.SFile f) {
        Layout b = f.bag;
        int[][] out = new int[f.cells.size()][];
        double[] p = new double[2];
        for (int k = 0; k < out.length; k++) {
            double[] c = f.cells.get(k);
            double w = Double.MAX_VALUE, s = Double.MAX_VALUE, e = -Double.MAX_VALUE, n = -Double.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                f.proj.forward(c[i % 2 == 0 ? 0 : 2], c[i < 2 ? 1 : 3], p);
                w = Math.min(w, (p[0] - b.x0) / b.cell);
                e = Math.max(e, (p[0] - b.x0) / b.cell);
                s = Math.min(s, (p[1] - b.y0) / b.cell);
                n = Math.max(n, (p[1] - b.y0) / b.cell);
            }
            double gx = e - w, gy = n - s;
            out[k] = new int[]{(int) (w - gx), (int) (s - gy), (int) (e + gx), (int) (n + gy)};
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
            for (Part p : parts(f, w)) {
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
        ByteBuffer src = null;
        if (p.length > 0) {
            byte[] in = Http.range(f.url, p.offset, p.length, cancel);
            if (counter != null) counter.addAndGet(in.length);
            src = ByteBuffer.wrap(in).order(ByteOrder.LITTLE_ENDIAN);
        }
        long pitch = 4L * f.bag.width * w.step;
        // North row first in the GeoTIFF, so a run of rows is written in one go from its northern end.
        ByteBuffer dst = ByteBuffer.allocate(4 * w.cols * p.rows).order(ByteOrder.LITTLE_ENDIAN);
        for (int r = p.rows - 1; r >= 0; r--) {
            int at = (int) (pitch * r);
            for (int c = 0; c < w.cols; c++) {
                boolean read = src != null && c >= p.from && c <= p.to;
                dst.putFloat(read ? src.getFloat(at + 4 * (c - p.from) * w.step) : NODATA);
            }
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
