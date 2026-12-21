package dev.leita.codec;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BitPackingTest {

  @TempDir Path dir;

  private static int[] randomBlock(final Random random, final int bits) {
    final int[] values = new int[BitPacking.BLOCK_SIZE];
    final long bound = bits == 0 ? 1 : 1L << bits;
    for (int i = 0; i < values.length; i++) {
      values[i] = (int) (random.nextLong() & (bound - 1));
    }
    return values;
  }

  private int[] roundTrip(final int[] block) {
    final Path file = dir.resolve("block-" + System.nanoTime());
    try (IndexOutput out = new IndexOutput(file)) {
      BitPacking.pack(block, out);
      out.writeByte((byte) 0x5A);
      CodecUtil.writeFooter(out);
    }
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment segment = MappedFile.map(file, arena);
      final int[] decoded = new int[BitPacking.BLOCK_SIZE];
      final long end = BitPacking.unpack(segment, 0, decoded);
      assertThat(new ByteReader(segment, end).readByte()).isEqualTo((byte) 0x5A);
      return decoded;
    }
  }

  @Test
  void every_bit_width_round_trips_and_has_the_documented_size() {
    final Random random = new Random(7);
    for (int bits = 0; bits <= 31; bits++) {
      final int[] block = randomBlock(random, bits);
      if (bits > 0) {
        block[0] = (int) ((1L << bits) - 1);
      }
      assertThat(roundTrip(block)).as("width %d", bits).isEqualTo(block);
      final ByteBlockOutput out = new ByteBlockOutput();
      BitPacking.pack(block, out);
      assertThat(out.getFilePointer())
          .isEqualTo(BitPacking.packedSize(BitPacking.bitsRequired(block, 128)));
    }
  }

  @Test
  void all_zero_block_takes_a_single_byte() {
    final ByteBlockOutput out = new ByteBlockOutput();
    BitPacking.pack(new int[BitPacking.BLOCK_SIZE], out);
    assertThat(out.toByteArray()).containsExactly(0);
  }

  @Test
  void full_width_values_round_trip() {
    final int[] block = new int[BitPacking.BLOCK_SIZE];
    for (int i = 0; i < block.length; i++) {
      block[i] = i % 2 == 0 ? Integer.MAX_VALUE : i;
    }
    assertThat(roundTrip(block)).isEqualTo(block);
  }

  @Test
  void bits_required_is_the_width_of_the_largest_value() {
    assertThat(BitPacking.bitsRequired(new int[] {0, 0, 0}, 3)).isZero();
    assertThat(BitPacking.bitsRequired(new int[] {1, 0}, 2)).isEqualTo(1);
    assertThat(BitPacking.bitsRequired(new int[] {255, 3}, 2)).isEqualTo(8);
    assertThat(BitPacking.bitsRequired(new int[] {256}, 1)).isEqualTo(9);
  }
}
