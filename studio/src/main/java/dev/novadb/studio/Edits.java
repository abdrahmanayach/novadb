package dev.novadb.studio;

import dev.novadb.Database;
import dev.novadb.sql.SqlResult;
import java.util.*;

/** Track by object identity so identical rows remain distinct after sorting. */
final class Edits {
    private final Map<List<Object>, List<Object>> original = new IdentityHashMap<>();
    private final List<Database.Change> deleted = new ArrayList<>();
    private final Set<List<Object>> pending = Collections.newSetFromMap(new IdentityHashMap<>());

    Edits(SqlResult result) {
        for (int i = 0; i < result.originals().size(); i++)
            original.put(result.rows().get(i), result.originals().get(i));
    }

    void replace(List<Object> previous, List<Object> next) {
        var before = original.remove(previous);
        pending.remove(previous);
        if (next == null) {
            if (before != null) deleted.add(new Database.Change(before, null));
        } else {
            if (before != null) original.put(next, before);
            if (!next.equals(before)) pending.add(next);
        }
    }

    int count() { return deleted.size() + pending.size(); }

    boolean changed(List<Object> row) { return pending.contains(row); }

    List<Database.Change> changes(List<List<Object>> displayed) {
        var result = new ArrayList<>(deleted);
        for (var row : displayed) {
            if (pending.contains(row)) result.add(new Database.Change(original.get(row), row));
        }
        return List.copyOf(result);
    }
}
