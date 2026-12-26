package com.rajozost.anticheat.live.net;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** A growable big-endian byte buffer with the 1.8 protocol's types (VarInt, string, position, item stack). */
public final class Buf {

    private byte[] data;
    private int read;
    private int write;

    public Buf() {
        this(64);
    }

    public Buf(int capacity) {
        data = new byte[capacity];
    }

    /** A buffer to read {@code length} bytes of {@code bytes} from {@code offset}. */
    public static Buf wrap(byte[] bytes, int offset, int length) {
        Buf b = new Buf(0);
        b.data = bytes;
        b.read = offset;
        b.write = offset + length;
        return b;
    }

    public int readable() {
        return write - read;
    }

    public byte[] array() {
        return data;
    }

    public int readerIndex() {
        return read;
    }

    public int writerIndex() {
        return write;
    }

    public byte[] toArray() {
        return Arrays.copyOfRange(data, read, write);
    }

    private void ensure(int n) {
        if (write + n > data.length) {
            data = Arrays.copyOf(data, Math.max(data.length * 2, write + n));
        }
    }

    // ---- write -------------------------------------------------------------------------------------------------------

    public Buf writeByte(int v) {
        ensure(1);
        data[write++] = (byte) v;
        return this;
    }

    public Buf writeBoolean(boolean v) {
        return writeByte(v ? 1 : 0);
    }

    public Buf writeShort(int v) {
        ensure(2);
        data[write++] = (byte) (v >>> 8);
        data[write++] = (byte) v;
        return this;
    }

    public Buf writeInt(int v) {
        ensure(4);
        data[write++] = (byte) (v >>> 24);
        data[write++] = (byte) (v >>> 16);
        data[write++] = (byte) (v >>> 8);
        data[write++] = (byte) v;
        return this;
    }

    public Buf writeLong(long v) {
        writeInt((int) (v >>> 32));
        return writeInt((int) v);
    }

    public Buf writeFloat(float v) {
        return writeInt(Float.floatToIntBits(v));
    }

    public Buf writeDouble(double v) {
        return writeLong(Double.doubleToLongBits(v));
    }

    public Buf writeVarInt(int v) {
        while ((v & ~0x7F) != 0) {
            writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        return writeByte(v);
    }

    public Buf writeString(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        writeVarInt(b.length);
        return writeBytes(b, 0, b.length);
    }

    public Buf writeBytes(byte[] b, int off, int len) {
        ensure(len);
        System.arraycopy(b, off, data, write, len);
        write += len;
        return this;
    }

    /** 1.8 block position: x 26 bits, y 12 bits, z 26 bits. */
    public Buf writePosition(int x, int y, int z) {
        return writeLong(((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (z & 0x3FFFFFF));
    }

    /** An item stack without NBT, or the empty slot ({@code id < 0}). */
    public Buf writeItem(int id, int count, int damage) {
        if (id <= 0) {
            return writeShort(-1);
        }
        writeShort(id);
        writeByte(count);
        writeShort(damage);
        return writeByte(0); // no NBT
    }

    // ---- read --------------------------------------------------------------------------------------------------------

    public int readByte() {
        if (read >= write) {
            throw new IndexOutOfBoundsException("end of packet");
        }
        return data[read++];
    }

    public int readUnsignedByte() {
        return readByte() & 0xFF;
    }

    public boolean readBoolean() {
        return readByte() != 0;
    }

    public int readShort() {
        return (short) ((readUnsignedByte() << 8) | readUnsignedByte());
    }

    public int readUnsignedShort() {
        return readShort() & 0xFFFF;
    }

    public int readInt() {
        return (readUnsignedByte() << 24) | (readUnsignedByte() << 16) | (readUnsignedByte() << 8) | readUnsignedByte();
    }

    public long readLong() {
        return ((long) readInt() << 32) | (readInt() & 0xFFFFFFFFL);
    }

    public float readFloat() {
        return Float.intBitsToFloat(readInt());
    }

    public double readDouble() {
        return Double.longBitsToDouble(readLong());
    }

    public int readVarInt() {
        int value = 0;
        int shift = 0;
        while (true) {
            int b = readByte();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
            if (shift > 35) {
                throw new IllegalStateException("VarInt too big");
            }
        }
    }

    public String readString() {
        int len = readVarInt();
        String s = new String(data, read, len, StandardCharsets.UTF_8);
        read += len;
        return s;
    }

    public Buf writeUuid(UUID u) {
        return writeLong(u.getMostSignificantBits()).writeLong(u.getLeastSignificantBits());
    }

    public long readVarLong() {
        long value = 0;
        int shift = 0;
        while (true) {
            int b = readByte();
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
            if (shift > 63) {
                throw new IllegalStateException("VarLong too big");
            }
        }
    }

    /** A block position in the 1.14+ layout (x 26 bits, z 26 bits, y 12 bits). */
    public Buf writePosition14(int x, int y, int z) {
        return writeLong(((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (long) (y & 0xFFF));
    }

    public UUID readUuid() {
        return new UUID(readLong(), readLong());
    }

    public void skip(int n) {
        read += n;
    }

    /** x, y, z of a 1.8 position into {@code out}. */
    public void readPosition(int[] out) {
        long v = readLong();
        out[0] = (int) (v >> 38);
        out[1] = (int) ((v << 26) >> 52);
        out[2] = (int) ((v << 38) >> 38);
    }

    /** An item stack: {@code {id, count, damage}}, id -1 for empty; its NBT is skipped. */
    public int[] readItem() {
        int id = readShort();
        if (id < 0) {
            return new int[] {-1, 0, 0};
        }
        int count = readByte();
        int damage = readShort();
        skipNbt();
        return new int[] {id, count, damage};
    }

    /** A root NBT tag as an item carries it: 0 = none, else a named compound. */
    private void skipNbt() {
        int type = readByte();
        if (type == 0) {
            return;
        }
        skip(readUnsignedShort()); // root name
        skipTag(type);
    }

    private void skipTag(int type) {
        switch (type) {
            case 1:
                skip(1);
                break;
            case 2:
                skip(2);
                break;
            case 3:
            case 5:
                skip(4);
                break;
            case 4:
            case 6:
                skip(8);
                break;
            case 7:
                skip(readInt());
                break;
            case 8:
                skip(readUnsignedShort());
                break;
            case 9: {
                int inner = readByte();
                int n = readInt();
                for (int i = 0; i < n; i++) {
                    skipTag(inner);
                }
                break;
            }
            case 10:
                while (true) {
                    int t = readByte();
                    if (t == 0) {
                        break;
                    }
                    skip(readUnsignedShort());
                    skipTag(t);
                }
                break;
            case 11:
                skip(readInt() * 4);
                break;
            default:
                throw new IllegalStateException("NBT type " + type);
        }
    }

    /** Entity metadata (1.8): every entry's value by its index, an item as {@link #readItem}, positions left out. */
    public Map<Integer, Object> readMetadata() {
        Map<Integer, Object> entries = new TreeMap<>();
        while (true) {
            int header = readUnsignedByte();
            if (header == 0x7F) {
                return entries;
            }
            int index = header & 0x1F;
            switch (header >> 5) {
                case 0:
                    entries.put(index, (byte) readByte());
                    break;
                case 1:
                    entries.put(index, (short) readShort());
                    break;
                case 2:
                    entries.put(index, readInt());
                    break;
                case 3:
                    entries.put(index, readFloat());
                    break;
                case 4:
                    entries.put(index, readString());
                    break;
                case 5:
                    entries.put(index, readItem());
                    break;
                default: // 6 a block position, 7 a rotation
                    skip(12);
                    break;
            }
        }
    }

    /** Entity metadata (1.8): the flags byte (index 0), or -1 if the packet has none. */
    public int readMetadataFlags() {
        Object flags = readMetadata().get(0);
        return flags instanceof Byte ? (Byte) flags & 0xFF : -1;
    }
}
