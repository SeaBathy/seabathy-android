package com.seabathy.bathypicker.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The credit carried inside a GeoTIFF, in TIFF's own Copyright field (tag 33432), so a depth file
 * keeps saying whose data it is when it is copied, shared or opened in another app.
 *
 * Writing adds a new first directory at the end of the file (the old one's entries plus the
 * credit) and points the header at it; not one byte of the depths moves. Classic and BigTIFF.
 */
public final class TiffCredit {
    private TiffCredit() {}

    private static final int COPYRIGHT = 33432;
    private static final int ASCII = 2;
    private static final int MAX_ENTRIES = 4096;
    private static final int MAX_TEXT = 4000;

    /** One directory as read: its entries (raw, in order) and what follows it. */
    private static final class Dir {
        boolean big;
        ByteOrder order;
        final List<byte[]> entries = new ArrayList<>();
        long next;
    }

    /** The file's credit, or "" when it has none (or isn't a readable TIFF). Leaves the channel's position alone. */
    public static String read(FileChannel ch) {
        try {
            Dir d = dir(ch);
            for (byte[] e : d.entries) {
                ByteBuffer b = ByteBuffer.wrap(e).order(d.order);
                if ((b.getShort(0) & 0xFFFF) != COPYRIGHT || b.getShort(2) != ASCII) continue;
                long n = d.big ? b.getLong(4) : b.getInt(4) & 0xFFFFFFFFL;
                if (n <= 1 || n > MAX_TEXT + 1) return "";
                int inline = d.big ? 8 : 4, at = d.big ? 12 : 8;
                byte[] text = new byte[(int) n];
                if (n <= inline) System.arraycopy(e, at, text, 0, (int) n);
                else full(ch, d.big ? b.getLong(at) : b.getInt(at) & 0xFFFFFFFFL, text);
                String s = new String(text, StandardCharsets.UTF_8);
                // A photographer's and an editor's notice may be split by a NUL; keep to one line of plain text.
                return s.replaceAll("[\\p{Cntrl}]+", " ").trim();
            }
        } catch (IOException | RuntimeException e) {
            return "";
        }
        return "";
    }

    public static String read(File f) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            return read(raf.getChannel());
        } catch (IOException e) {
            return "";
        }
    }

    /** Puts [credit] in the file, in place of any it had. The header is changed last: a write cut short leaves the file as it was. */
    public static void write(File f, String credit) throws IOException {
        String line = credit.replaceAll("[\\p{Cntrl}]+", " ").trim();
        if (line.isEmpty()) return;
        byte[] text = (line + "\0").getBytes(StandardCharsets.UTF_8);
        if (text.length > MAX_TEXT) return;
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            FileChannel ch = raf.getChannel();
            Dir d = dir(ch);
            int esize = d.big ? 20 : 12, inline = d.big ? 8 : 4;
            long textAt = (ch.size() + 7) & ~7L;
            long dirAt = (textAt + text.length + 7) & ~7L;
            if (!d.big && dirAt + 6 + 12L * (d.entries.size() + 1) > 0xFFFFFFFFL) return;  // no room for a 32-bit address

            ByteBuffer mine = ByteBuffer.allocate(esize).order(d.order);
            mine.putShort((short) COPYRIGHT).putShort((short) ASCII);
            if (d.big) mine.putLong(text.length); else mine.putInt(text.length);
            if (text.length <= inline) mine.put(text);
            else if (d.big) mine.putLong(textAt); else mine.putInt((int) textAt);

            List<byte[]> all = new ArrayList<>();
            boolean placed = false;
            for (byte[] e : d.entries) {
                int tag = ByteBuffer.wrap(e).order(d.order).getShort(0) & 0xFFFF;
                if (tag == COPYRIGHT) continue;
                if (!placed && tag > COPYRIGHT) {  // entries go in order of tag
                    all.add(mine.array());
                    placed = true;
                }
                all.add(e);
            }
            if (!placed) all.add(mine.array());

            ByteBuffer head = ByteBuffer.allocate(d.big ? 8 : 2).order(d.order);
            if (d.big) head.putLong(all.size()); else head.putShort((short) all.size());
            ByteBuffer tail = ByteBuffer.allocate(d.big ? 8 : 4).order(d.order);
            if (d.big) tail.putLong(d.next); else tail.putInt((int) d.next);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(head.array(), 0, head.capacity());
            for (byte[] e : all) out.write(e, 0, e.length);
            out.write(tail.array(), 0, tail.capacity());

            put(ch, textAt, text);
            put(ch, dirAt, out.toByteArray());
            ch.force(false);
            ByteBuffer first = ByteBuffer.allocate(d.big ? 8 : 4).order(d.order);
            if (d.big) first.putLong(dirAt); else first.putInt((int) dirAt);
            put(ch, d.big ? 8 : 4, first.array());
        }
    }

    private static Dir dir(FileChannel ch) throws IOException {
        byte[] h = new byte[16];
        full(ch, 0, h);
        Dir d = new Dir();
        if (h[0] == 'I' && h[1] == 'I') d.order = ByteOrder.LITTLE_ENDIAN;
        else if (h[0] == 'M' && h[1] == 'M') d.order = ByteOrder.BIG_ENDIAN;
        else throw new IOException("Not a TIFF");
        ByteBuffer b = ByteBuffer.wrap(h).order(d.order);
        int magic = b.getShort(2);
        if (magic != 42 && magic != 43) throw new IOException("Not a TIFF");
        d.big = magic == 43;
        long at = d.big ? b.getLong(8) : b.getInt(4) & 0xFFFFFFFFL;
        byte[] c = new byte[d.big ? 8 : 2];
        full(ch, at, c);
        ByteBuffer cb = ByteBuffer.wrap(c).order(d.order);
        long n = d.big ? cb.getLong(0) : cb.getShort(0) & 0xFFFF;
        if (n <= 0 || n > MAX_ENTRIES) throw new IOException("Not a readable TIFF");
        int esize = d.big ? 20 : 12;
        byte[] rest = new byte[(int) n * esize + (d.big ? 8 : 4)];
        full(ch, at + c.length, rest);
        for (int i = 0; i < n; i++) d.entries.add(java.util.Arrays.copyOfRange(rest, i * esize, (i + 1) * esize));
        ByteBuffer nb = ByteBuffer.wrap(rest).order(d.order);
        d.next = d.big ? nb.getLong((int) n * esize) : nb.getInt((int) n * esize) & 0xFFFFFFFFL;
        return d;
    }

    private static void full(FileChannel ch, long at, byte[] into) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(into);
        while (b.hasRemaining()) {
            int n = ch.read(b, at + b.position());
            if (n < 0) throw new IOException("The file ends early");
        }
    }

    private static void put(FileChannel ch, long at, byte[] from) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(from);
        while (b.hasRemaining()) ch.write(b, at + b.position());
    }
}
