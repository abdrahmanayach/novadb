package dev.novadb;

import java.util.*;

/** Match references against the pre-statement rows, even when two keys swap. */
final class Cascades {
    private record Event(String table, List<Object> before, List<Object> after) {}

    private final Map<String, Table> original;
    private final Map<String, IdentityHashMap<List<Object>, List<Object>>> edits = new HashMap<>();
    private final Deque<Event> pending = new ArrayDeque<>();

    Cascades(Map<String, Table> original) {
        this.original = original;
    }

    void change(String name, List<Object> before, List<Object> after) {
        var changes = edits.computeIfAbsent(name, ignored -> new IdentityHashMap<>());
        if (changes.containsKey(before)) {
            if (Objects.equals(changes.get(before), after)) return;
            throw new IllegalArgumentException("Conflicting cascading changes on " + name);
        }
        changes.put(before, after);
        pending.add(new Event(name, before, after));
    }

    Map<String, Table> resolve(String name, List<Database.Change> inserts) {
        while (!pending.isEmpty()) {
            Event event = pending.remove();
            original.forEach((child, table) -> {
                for (var fk : table.keys.foreign()) {
                    if (fk.parent().equals(event.table) && (event.after == null ? fk.delete() : fk.update()))
                        propagate(event, child, table, fk);
                }
            });
        }
        edits.computeIfAbsent(name, ignored -> new IdentityHashMap<>());
        var candidate = new LinkedHashMap<>(original);
        edits.forEach((target, changes) -> {
            var table = original.get(target);
            var next = new Table(table.columns, table.keys);
            next.sequence = table.sequence;
            for (var row : table.rows) {
                if (!changes.containsKey(row)) next.rows.add(row);
                else if (changes.get(row) != null) next.append(changes.get(row));
            }
            if (target.equals(name))
                for (var change : inserts) next.append(change.after());
            candidate.put(target, next);
        });
        return candidate;
    }

    private void propagate(Event event, String child, Table table, Keys.Foreign fk) {
        var parent = original.get(event.table);
        var remote = parent.indexes(fk.remote());
        var local = table.indexes(fk.local());
        var key = Table.tuple(event.before, remote);
        if (key.contains(null) || event.after != null && key.equals(Table.tuple(event.after, remote))) return;
        for (var row : table.rows) {
            if (!key.equals(Table.tuple(row, local))) continue;
            if (event.after == null) change(child, row, null);
            else {
                var updated = new ArrayList<>(row);
                for (int i = 0; i < local.size(); i++) updated.set(local.get(i), event.after.get(remote.get(i)));
                change(child, row, updated);
            }
        }
    }
}
