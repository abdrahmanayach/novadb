package dev.novadb;

import java.util.*;

/** Table-level keys supplement the inline constraints stored in Column. */
public record Keys(List<String> primary, List<Foreign> foreign) {
    public static final Keys EMPTY = new Keys(List.of(), List.of());

    public Keys {
        primary = fields(primary);
        foreign = List.copyOf(foreign);
    }

    public record Foreign(List<String> local, String parent, List<String> remote,
                          boolean update, boolean delete) {
        public Foreign {
            Column.validateName(parent);
            local = fields(local);
            remote = fields(remote);
            if (local.isEmpty() || local.size() != remote.size())
                throw new IllegalArgumentException("Foreign key widths differ");
        }
    }

    private static List<String> fields(List<String> names) {
        names.forEach(Column::validateName);
        if (new HashSet<>(names).size() != names.size())
            throw new IllegalArgumentException("Repeated key column");
        return List.copyOf(names);
    }
}
