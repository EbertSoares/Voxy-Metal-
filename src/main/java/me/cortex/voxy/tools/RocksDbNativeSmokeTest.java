package me.cortex.voxy.tools;

import org.rocksdb.Options;
import org.rocksdb.RocksDB;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;

/** Validates the exact reduced RocksDB JAR bundled by Voxy on macOS ARM64. */
public final class RocksDbNativeSmokeTest {
    private RocksDbNativeSmokeTest() {}

    public static void main(String[] args) throws Exception {
        RocksDB.loadLibrary();
        Path directory = Files.createTempDirectory("voxy-rocksdb-native-smoke-");
        byte[] key = "voxy-metal".getBytes(StandardCharsets.UTF_8);
        byte[] expected = "rocksdb-ok".getBytes(StandardCharsets.UTF_8);
        try (Options options = new Options().setCreateIfMissing(true);
             RocksDB database = RocksDB.open(options, directory.toString())) {
            database.put(key, expected);
            byte[] actual = database.get(key);
            if (!Arrays.equals(expected, actual)) {
                throw new AssertionError("RocksDB round trip returned unexpected data");
            }
            System.out.println("ROCKSDB NATIVE SMOKE OK — macOS ARM64 database opened and round-tripped data");
        } finally {
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception exception) {
                        throw new RuntimeException(exception);
                    }
                });
            }
        }
    }
}
