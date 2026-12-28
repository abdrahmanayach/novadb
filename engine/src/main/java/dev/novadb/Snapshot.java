package dev.novadb;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32C;
import java.util.zip.CheckedOutputStream;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

/** Version 3 adds optional keys and views to a complete catalog and all rows in a single checksummed snapshot. */
final class Snapshot {
    private static final int MAGIC = 0x4E4F5641; // NOVA
    private static final int VERSION = 3;
    private static final long SIZE_LIMIT = 16 * 1024 * 1024;

    private Snapshot() {}

    static void write(Path path, Map<String, Table> tables, Map<String, String> views) throws IOException {
        int version = views.isEmpty() && tables.values().stream().allMatch(t -> t.keys.equals(Keys.EMPTY))
                ? 2 : VERSION;
        Path temp = Files.createTempFile(path.getParent(), "nova-", ".pending");
        try {
            try (FileChannel file = FileChannel.open(temp, WRITE)) {
                var crc = new CRC32C();
                var buffer = new BufferedOutputStream(Channels.newOutputStream(file));
                var out = new DataOutputStream(new CheckedOutputStream(buffer, crc));
                out.writeInt(MAGIC);
                out.writeInt(version);
                out.writeInt(tables.size());
                for (var entry : tables.entrySet()) {
                    out.writeUTF(entry.getKey());
                    writeTable(out, entry.getValue());
                    if (version >= 3) writeKeys(out, entry.getValue().keys);
                }
                if (version >= 3) {
                    out.writeInt(views.size());
                    for (var view : views.entrySet()) {
                        out.writeUTF(view.getKey());
                        out.writeUTF(view.getValue());
                    }
                }
                out.writeInt((int) crc.getValue());
                out.flush();
                if (file.size() > SIZE_LIMIT) throw new IOException("Snapshot exceeds 16 MiB");
                file.force(true);
            }
            backupLegacyFile(path, version);
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** Keep the original bytes on upgrade. Never overwrite a previous backup. */
    static void backupLegacyFile(Path path, int version) throws IOException {
        if (Files.notExists(path)) return;
        int previous;
        try (var header = new DataInputStream(Files.newInputStream(path))) {
            if (header.readInt() != MAGIC) throw new IOException("Invalid header");
            previous = header.readInt();
            if (previous >= version) return;
        }
        Path backup = path.resolveSibling(path.getFileName() + ".v" + previous + ".bak");
        if (Files.exists(backup)) {
            if (Files.mismatch(backup, path) == -1) return;
            backup = path.resolveSibling(path.getFileName() + "." + java.util.UUID.randomUUID() + ".v" + previous + ".bak");
        }
        Files.copy(path, backup);
        try (FileChannel saved = FileChannel.open(backup, WRITE)) {
            saved.force(true);
        }
    }

    static void writeSchema(DataOutputStream out, Table table) throws IOException {
        var schema = new Table(table.columns, table.keys);
        schema.sequence = table.sequence;
        writeTable(out, schema);
        writeKeys(out, table.keys);
    }

    static Table readSchema(DataInputStream in) throws IOException {
        Table table = readTable(in, VERSION);
        if (!table.rows.isEmpty()) throw new IOException("Unexpected inline rows");
        return table;
    }

    private static void writeKeys(DataOutputStream out, Keys keys) throws IOException {
        out.writeUTF(String.join(",", keys.primary()));
        out.writeInt(keys.foreign().size());
        for (var fk : keys.foreign()) {
            out.writeUTF(String.join(",", fk.local()));
            out.writeUTF(fk.parent());
            out.writeUTF(String.join(",", fk.remote()));
            out.writeBoolean(fk.update());
            out.writeBoolean(fk.delete());
        }
    }

    private static Keys readKeys(DataInputStream in) throws IOException {
        String primary = in.readUTF();
        var foreign = new ArrayList<Keys.Foreign>();
        int count = readCount(in);
        for (int i = 0; i < count; i++) {
            foreign.add(new Keys.Foreign(java.util.List.of(in.readUTF().split(",")), in.readUTF(),
                    java.util.List.of(in.readUTF().split(",")), in.readBoolean(), in.readBoolean()));
        }
        return new Keys(primary.isEmpty() ? java.util.List.of() : java.util.List.of(primary.split(",")), foreign);
    }

    private static void writeTable(DataOutputStream out, Table table) throws IOException {
        out.writeInt(table.columns.size());
        for (Column column : table.columns) {
            out.writeUTF(column.name());
            out.writeUTF(column.type().name());
            out.writeInt(column.length());
            out.writeBoolean(column.required());
            out.writeBoolean(column.unique());
            out.writeBoolean(column.primary());
            out.writeBoolean(column.auto());
            writeValue(out, column.defaultValue());
            out.writeBoolean(column.reference() != null);
            if (column.reference() != null) {
                out.writeUTF(column.reference().table());
                out.writeUTF(column.reference().column());
            }
            out.writeBoolean(column.check() != null);
            if (column.check() != null) {
                out.writeUTF(column.check().operator());
                out.writeUTF(column.check().value().toString());
            }
        }
        out.writeLong(table.sequence);
        out.writeInt(table.rows.size());
        for (var row : table.rows) {
            for (Object value : row) writeValue(out, value);
        }
    }

    private static void writeValue(DataOutputStream out, Object value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) out.writeUTF(value.toString());
    }

    private static Column readColumn(DataInputStream in, int version) throws IOException {
        String name = in.readUTF();
        Column.Type type = Column.Type.valueOf(in.readUTF());
        if (version == 1) {
            if (type != Column.Type.INTEGER && type != Column.Type.TEXT)
                throw new IOException("Invalid legacy type");
            return new Column(name, type, 0, true, false, false, false, null, null, null);
        }
        int length = in.readInt();
        boolean required = in.readBoolean();
        boolean unique = in.readBoolean();
        boolean primary = in.readBoolean();
        boolean auto = in.readBoolean();
        var decoder = new Column(name, type, length, required, unique, primary, auto, null, null, null);
        Object fallback = in.readBoolean() ? decoder.parse(in.readUTF()) : null;
        var ref = in.readBoolean() ? new Column.Reference(in.readUTF(), in.readUTF()) : null;
        var check = in.readBoolean() ? new Column.Check(in.readUTF(), decoder.parse(in.readUTF())) : null;
        return new Column(name, type, length, required, unique, primary, auto, fallback, ref, check);
    }

    static Map<String, Table> read(Path path, Map<String, String> views) throws IOException {
        if (Files.size(path) > SIZE_LIMIT) throw new IOException("Snapshot exceeds 16 MiB");
        byte[] bytes = Files.readAllBytes(path);
        if (bytes.length < 16) throw new IOException("Truncated NovaDB file");
        int payload = bytes.length - Integer.BYTES;
        var crc = new CRC32C();
        crc.update(bytes, 0, payload);
        int expected = java.nio.ByteBuffer.wrap(bytes).getInt(payload);
        if ((int) crc.getValue() != expected) throw new IOException("Checksum mismatch");

        var in = new DataInputStream(new ByteArrayInputStream(bytes, 0, payload));
        if (in.readInt() != MAGIC) throw new IOException("Invalid NovaDB signature");
        int version = in.readInt();
        if (version < 1 || version > VERSION) throw new IOException("Unsupported NovaDB version");
        var tables = new LinkedHashMap<String, Table>();
        try {
            int count = readCount(in);
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                Column.validateName(name);
                if (tables.containsKey(name)) throw new IOException("Duplicate table");
                tables.put(name, readTable(in, version));
            }
            if (version >= 3) {
                int viewCount = readCount(in);
                for (int i = 0; i < viewCount; i++) {
                    String name = in.readUTF();
                    Column.validateName(name);
                    if (tables.containsKey(name) || views.put(name, in.readUTF()) != null)
                        throw new IOException("Duplicate view");
                }
            }
            Table.validate(tables);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid table schema", invalid);
        }
        if (in.available() != 0) throw new IOException("Trailing snapshot data");
        return tables;
    }

    private static Table readTable(DataInputStream in, int version) throws IOException {
        int width = readCount(in);
        if (width > 256) throw new IOException("Too many columns");
        var columns = new ArrayList<Column>();
        for (int i = 0; i < width; i++) {
            columns.add(readColumn(in, version));
        }
        var table = new Table(columns);
        if (version >= 2) table.sequence = in.readLong();
        int count = readCount(in);
        for (int i = 0; i < count; i++) {
            var row = new ArrayList<>();
            for (Column column : columns) {
                if (version == 1) {
                    row.add(column.type() == Column.Type.INTEGER ? in.readInt() : in.readUTF());
                } else {
                    row.add(in.readBoolean() ? column.parse(in.readUTF()) : null);
                }
            }
            table.append(row);
        }
        if (version < 3) return table;
        var result = new Table(columns, readKeys(in));
        result.sequence = table.sequence;
        result.rows.addAll(table.rows);
        return result;
    }

    private static int readCount(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > in.available()) throw new IOException("Invalid record count");
        return count;
    }
}
