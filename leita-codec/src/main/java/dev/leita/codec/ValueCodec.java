package dev.leita.codec;

import dev.leita.core.LeitaCorruptionException;
import dev.leita.core.LeitaIndexException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact binary encoding of JSON-like documents (maps, lists, strings, numbers, booleans, null).
 */
public final class ValueCodec {

  private static final byte NULL = 0;
  private static final byte TRUE = 1;
  private static final byte FALSE = 2;
  private static final byte LONG = 3;
  private static final byte DOUBLE = 4;
  private static final byte STRING = 5;
  private static final byte LIST = 6;
  private static final byte MAP = 7;

  private ValueCodec() {}

  public static byte[] encode(final Map<String, Object> document) {
    final ByteBlockOutput out = new ByteBlockOutput();
    write(out, document);
    return out.toByteArray();
  }

  public static void write(final DataOutput out, final Object value) {
    switch (value) {
      case null -> out.writeByte(NULL);
      case Boolean b -> out.writeByte(b ? TRUE : FALSE);
      case Integer i -> writeLong(out, i);
      case Long l -> writeLong(out, l);
      case Short s -> writeLong(out, s);
      case Byte b -> writeLong(out, b);
      case Double d -> writeDouble(out, d);
      case Float f -> writeDouble(out, f);
      case Number n -> writeDouble(out, n.doubleValue());
      case String s -> {
        out.writeByte(STRING);
        out.writeString(s);
      }
      case Collection<?> list -> {
        out.writeByte(LIST);
        out.writeVInt(list.size());
        for (final Object element : list) {
          write(out, element);
        }
      }
      case Map<?, ?> map -> {
        out.writeByte(MAP);
        out.writeVInt(map.size());
        for (final Map.Entry<?, ?> entry : map.entrySet()) {
          out.writeString(String.valueOf(entry.getKey()));
          write(out, entry.getValue());
        }
      }
      default ->
          throw new LeitaIndexException(
              "unsupported value type [" + value.getClass().getName() + "] in document");
    }
  }

  private static void writeLong(final DataOutput out, final long value) {
    out.writeByte(LONG);
    out.writeVLong((value << 1) ^ (value >> 63));
  }

  private static void writeDouble(final DataOutput out, final double value) {
    out.writeByte(DOUBLE);
    out.writeLong(Double.doubleToRawLongBits(value));
  }

  @SuppressWarnings("unchecked")
  public static Map<String, Object> decodeDocument(final ByteReader in) {
    final Object value = read(in);
    if (value instanceof Map<?, ?> map) {
      return (Map<String, Object>) map;
    }
    throw new LeitaCorruptionException("stored document is not an object");
  }

  public static Object read(final ByteReader in) {
    final byte tag = in.readByte();
    switch (tag) {
      case NULL:
        return null;
      case TRUE:
        return Boolean.TRUE;
      case FALSE:
        return Boolean.FALSE;
      case LONG:
        {
          final long zigzag = in.readVLong();
          return (zigzag >>> 1) ^ -(zigzag & 1);
        }
      case DOUBLE:
        return Double.longBitsToDouble(in.readLong());
      case STRING:
        return in.readString();
      case LIST:
        {
          final int size = in.readVInt();
          final List<Object> list = new ArrayList<>(size);
          for (int i = 0; i < size; i++) {
            list.add(read(in));
          }
          return list;
        }
      case MAP:
        {
          final int size = in.readVInt();
          final Map<String, Object> map = new LinkedHashMap<>();
          for (int i = 0; i < size; i++) {
            final String key = in.readString();
            map.put(key, read(in));
          }
          return map;
        }
      default:
        throw new LeitaCorruptionException("unknown value tag " + tag + " in stored document");
    }
  }
}
