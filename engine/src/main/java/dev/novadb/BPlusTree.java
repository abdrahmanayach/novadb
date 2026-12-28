package dev.novadb;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * Immutable B+ tree. Keys are indirect: each separator references the first row
 * of its child. This permits even an overflow-sized key without truncation.
 * The leaf directory gives ordered sibling traversal across copy-on-write roots.
 */
final class BPlusTree {
    private static final int FANOUT = 128;
    private record Node(int page, int first) {}
    final Index index;
    final List<Integer> leaves;
    final List<Integer> branches;
    private final List<Integer> fields;
    private final Pages pages;
    private final Map<Integer, Integer> positions = new HashMap<>();

    BPlusTree(Pages pages, Index index, Table table, List<Integer> leaves, List<Integer> branches) {
        this.pages = pages;
        this.index = index;
        this.fields = table.indexes(index.columns());
        this.leaves = List.copyOf(leaves);
        this.branches = List.copyOf(branches);
        for (int i = 0; i < leaves.size(); i++) positions.put(leaves.get(i), i);
    }

    int size() { return leaves.size() + branches.size(); }

    void retain(Pages.Batch batch) {
        leaves.forEach(batch::retain);
        branches.forEach(batch::retain);
    }

    private int compare(List<Object> a, List<Object> b) {
        for (int i : fields) {
            int order = Values.compare(a.get(i), b.get(i));
            if (order != 0) return order;
        }
        return 0;
    }

    private int comparePrefix(List<Object> row, List<Object> key) {
        for (int i = 0; i < key.size(); i++) {
            int order = Values.compare(row.get(fields.get(i)), key.get(i));
            if (order != 0) return order;
        }
        return 0;
    }

    private List<Integer> sorted(Table table) {
        var ids = new ArrayList<Integer>(table.rows.size());
        for (int i = 0; i < table.rows.size(); i++) ids.add(i);
        ids.sort((a, b) -> compare(table.rows.get(a), table.rows.get(b)));
        if (index.unique()) {
            for (int i = 1; i < ids.size(); i++) {
                var row = table.rows.get(ids.get(i));
                if (compare(row, table.rows.get(ids.get(i - 1))) == 0
                        && fields.stream().noneMatch(f -> row.get(f) == null))
                    throw new IllegalArgumentException("Duplicate key for " + index.name());
            }
        }
        return ids;
    }

    // Balance the last two groups instead of leaving a nearly empty rightmost node.
    private static int width(int remaining) {
        return remaining <= FANOUT ? remaining : remaining < 2 * FANOUT ? remaining / 2 : FANOUT;
    }

    BPlusTree build(Pages.Batch batch, Table table) throws IOException {
        var sorted = sorted(table);
        var nextLeaves = new ArrayList<Integer>();
        var level = new ArrayList<Node>();
        for (int start = 0; start < sorted.size();) {
            int length = width(sorted.size() - start);
            var data = ByteBuffer.allocate(length * 4);
            for (int i = start; i < start + length; i++) data.putInt(sorted.get(i));
            int page = store(batch, Pages.LEAF, data, leaves, nextLeaves);
            level.add(new Node(page, sorted.get(start)));
            start += length;
        }
        return assemble(batch, table, nextLeaves, level);
    }

    BPlusTree insert(Pages.Batch batch, Table table) throws IOException {
        if (leaves.isEmpty()) return build(batch, table);
        var row = table.rows.getLast();
        int lo = 1, hi = leaves.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            int first = pages.read(leaves.get(mid), Pages.LEAF).getInt();
            if (compare(table.rows.get(first), row) <= 0) lo = mid + 1;
            else hi = mid;
        }
        int target = lo - 1;
        var nextLeaves = new ArrayList<Integer>();
        var level = new ArrayList<Node>();
        for (int i = 0; i < leaves.size(); i++) {
            int id = leaves.get(i);
            var leaf = pages.read(id, Pages.LEAF);
            if (i != target) {
                batch.retain(id);
                nextLeaves.add(id);
                level.add(new Node(id, leaf.getInt()));
                continue;
            }
            var keys = new ArrayList<Integer>();
            while (leaf.hasRemaining()) keys.add(leaf.getInt());
            int pos = keys.size();
            while (pos > 0 && compare(table.rows.get(keys.get(pos - 1)), row) > 0) pos--;
            keys.add(pos, table.rows.size() - 1);
            for (int start = 0; start < keys.size();) {
                int length = width(keys.size() - start);
                var data = ByteBuffer.allocate(4 * length);
                for (int j = start; j < start + length; j++) data.putInt(keys.get(j));
                int page = batch.put(Pages.LEAF, data.array());
                nextLeaves.add(page);
                level.add(new Node(page, keys.get(start)));
                start += length;
            }
        }
        return assemble(batch, table, nextLeaves, level);
    }

    private BPlusTree assemble(Pages.Batch batch, Table table, List<Integer> nextLeaves,
                               List<Node> level) throws IOException {
        var nextBranches = new ArrayList<Integer>();
        while (level.size() > 1) {
            var next = new ArrayList<Node>();
            for (int start = 0; start < level.size();) {
                int length = width(level.size() - start);
                var data = ByteBuffer.allocate(length * 8);
                for (int i = start; i < start + length; i++) {
                    var child = level.get(i);
                    data.putInt(child.page).putInt(child.first);
                }
                int page = store(batch, Pages.BRANCH, data, branches, nextBranches);
                next.add(new Node(page, level.get(start).first));
                start += length;
            }
            level = next;
        }
        return new BPlusTree(pages, index, table, nextLeaves, nextBranches);
    }

    private int store(Pages.Batch batch, int kind, ByteBuffer data,
                      List<Integer> previous, List<Integer> next) throws IOException {
        int pos = next.size();
        int id;
        if (pos < previous.size() && data.flip().equals(pages.read(previous.get(pos), kind))) {
            id = previous.get(pos);
            batch.retain(id);
        } else id = batch.put(kind, data.array());
        next.add(id);
        return id;
    }

    List<List<Object>> find(Table table, String op, List<Object> key) throws IOException {
        if (leaves.isEmpty()) return List.of();
        int start = 0;
        if (!op.startsWith("<") && !branches.isEmpty()) {
            int page = branches.getLast();
            var visited = new HashSet<Integer>();
            while (!positions.containsKey(page)) {
                if (!visited.add(page) || visited.size() > 16) throw new IOException("Invalid index path");
                var node = pages.read(page, Pages.BRANCH);
                // Equal keys can straddle two children. Start just before the first equal separator.
                int lo = 1, hi = node.remaining() / 8;
                while (lo < hi) {
                    int mid = (lo + hi) >>> 1;
                    int first = node.getInt(mid * 8 + 4);
                    if (comparePrefix(table.rows.get(first), key) < 0) lo = mid + 1;
                    else hi = mid;
                }
                page = node.getInt((lo - 1) * 8);
            }
            start = positions.get(page);
        }
        var matches = new ArrayList<Integer>();
        scan: for (int i = start; i < leaves.size(); i++) {
            var leaf = pages.read(leaves.get(i), Pages.LEAF);
            if (i == start && !op.startsWith("<")) {
                int lo = 0, hi = leaf.remaining() / 4;
                while (lo < hi) {
                    int mid = (lo + hi) >>> 1;
                    int order = comparePrefix(table.rows.get(leaf.getInt(mid * 4)), key);
                    if (order < 0 || order == 0 && op.equals(">")) lo = mid + 1;
                    else hi = mid;
                }
                leaf.position(lo * 4);
            }
            while (leaf.hasRemaining()) {
                int id = leaf.getInt();
                int order = comparePrefix(table.rows.get(id), key);
                if (order > 0 && (op.equals("=") || op.startsWith("<"))) break scan;
                if (switch (op) {
                    case "=" -> order == 0;
                    case "<" -> order < 0;
                    case "<=" -> order <= 0;
                    case ">" -> order > 0;
                    case ">=" -> order >= 0;
                    default -> throw new IllegalArgumentException("Invalid index operator");
                }) matches.add(id);
            }
        }
        matches.sort(Integer::compare);
        return matches.stream().map(table.rows::get).toList();
    }

    void verify(Table table) throws IOException {
        var sorted = sorted(table);
        int position = 0;
        var level = new ArrayList<Node>();
        for (int id : leaves) {
            var leaf = pages.read(id, Pages.LEAF);
            if (position >= sorted.size()) throw new IOException("Unexpected leaf");
            level.add(new Node(id, sorted.get(position)));
            int length = leaf.remaining() / 4;
            if (length > FANOUT || length < (leaves.size() > 1 ? FANOUT / 2 : 1)
                    || length > sorted.size() - position || leaf.remaining() != length * 4)
                throw new IOException("Incorrect leaf size");
            while (leaf.hasRemaining())
                if (leaf.getInt() != sorted.get(position++)) throw new IOException("Incorrect index entry");
        }
        if (position != sorted.size()) throw new IOException("Missing index entries");
        int branch = 0;
        while (level.size() > 1) {
            var next = new ArrayList<Node>();
            for (int start = 0; start < level.size();) {
                int length = width(level.size() - start);
                if (branch >= branches.size()) throw new IOException("Missing branch");
                int id = branches.get(branch++);
                var data = pages.read(id, Pages.BRANCH);
                if (data.remaining() != length * 8) throw new IOException("Incorrect branch size");
                next.add(new Node(id, level.get(start).first));
                for (int i = start; i < start + length; i++) {
                    var child = level.get(i);
                    if (data.getInt() != child.page || data.getInt() != child.first)
                        throw new IOException("Incorrect separator");
                }
                start += length;
            }
            level = next;
        }
        if (branch != branches.size()) throw new IOException("Extra index branch");
    }
}
