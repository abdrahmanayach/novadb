# NovaDB

Java 25 embedded database with a JavaFX 25 desktop client. Use disposable data until recovery and compatibility testing are complete.

## Launch Studio on Windows

For a source checkout, follow **Build and test** below first. For a packaged copy, open the **NovaDB Studio** folder and double-click **NovaDB Studio.exe**. Keep the app, runtime and executable together in a writable location. No Maven command or separate Java installation is required to run this build.

Studio starts with studio-sample.nova next to this README. It contains four tables and 18 sample employees on first launch. All writes persist immediately. New database creates an empty .nova file and offers an editable example. Open database loads an existing file. The file picker uses Windows' native appearance.

- Press Ctrl+Enter to run the highlighted SQL or the entire editor if nothing is selected. Execute one statement at a time. The blue line marks execution and longer queries show a spinner until completion.
- Click a table name to load and run a 100-row preview. Undo restores the previous editor text. Use the arrow to expand column names without changing the editor.
- Click a column heading to sort the displayed rows. Copy uses the selected rows, or all rows if none are selected. Export CSV writes all displayed results in their current order. Exports contain raw data.
- Drag either pane divider to resize. The upper-right moon or sun switches themes. Hover to see the target mode. Opening a table moves focus to the SQL editor and preserves your table filter. Studio remembers your selection in .studio-theme.
- Query history (Ctrl+H) lets you search and preview the last 20 distinct successful queries for the connection. Open a result in a new tab to review it before running it. Switching databases clears history. Editor drafts survive switching during the same session only. Save any SQL you want to keep before closing.
- Ctrl+N creates a database and Ctrl+O opens one. Close Studio before opening the same file from the CLI.


## Editing data in Stage 4

- Choose New table to design columns, then Review SQL to open a new tab. Run the statement to create the table. Ctrl+T opens a blank query tab.
- Open a table from the explorer. In a full-row query, double-click a cell to open the row editor, or use Rows to add, edit, delete, inspect the schema or import CSV. Projected results are read-only unless they include every column in schema order.
- A blue edge marks a pending edit. Notifications distinguish pending edits from saved changes. Save changes validates the whole batch and writes once. Revert restores the last result. A failed save keeps your pending changes. Saving reruns the original SELECT, so filters or limits can hide a newly saved row.
- Import expects a UTF-8 CSV with a header matching the entire table in order. Unquoted NULL means null, quoted "NULL" means text. Imports are limited to 8 MiB and 10,000 records. Review imported rows before saving.
- Typed SQL writes persist immediately. Studio asks for confirmation before UPDATE, DELETE, TRUNCATE or DROP. The terminal and Java API execute directly.

## Build and test

Use a PowerShell terminal at the project root or open this folder as a Maven project in IntelliJ IDEA. Choose JDK 25 for both the project and Maven runner. On Windows with Maven 3.9 installed, run the following from the project root.

```powershell
.\verify.ps1
```

The script selects the locally installed OpenJDK 25.0.2 when present and restores JAVA_HOME on exit. With JAVA_HOME set to JDK 25, run `mvn test` directly for the engine suite.

After a successful build, run **verify-ui.ps1** from an interactive Windows session. It exercises filter focus, small windows, both themes, tabs, the designer and pending edits using temporary files under target/ui-checks. Run both suites before replacing an installed build.

After verification, use `.\package-studio.ps1 -Destination .\target\release` to build a new Windows app image. Choose a fresh destination for each build. The packager preserves existing installations. Start the new copy with `& ".\target\release\NovaDB Studio\NovaDB Studio.exe"`.

## Try SQL

Double-click novadb.cmd to open sandbox.nova in this folder. From PowerShell, use `.\novadb.cmd demo.nova` to select another file. Enter one statement per line. Try the following on a new database.

```sql
CREATE TABLE users (id INTEGER, name TEXT);
INSERT INTO users VALUES (1, 'Ahmed');
INSERT INTO users VALUES (2, 'Leila');
SELECT name FROM users WHERE id >= 1 ORDER BY id DESC LIMIT 5;
```

Use `.tables` to list tables and `.exit` to close. Reopen the same file and run `SELECT * FROM users;`. Each successful write persists immediately. In piped input, processing stops on the first error. Earlier writes remain committed.

### SQL subset

Call `new SqlEngine(db).execute(sql)` with one statement. A final semicolon is optional. Keywords and identifiers ignore case. Text comparisons are case-sensitive using Java String ordering. Escape a single quote by doubling it. Line comments start with two hyphens.

- CREATE TABLE supports INTEGER (INT), BIGINT, BOOLEAN, DECIMAL, DOUBLE, TEXT, VARCHAR(n), DATE, DATETIME and BLOB. Date/time literals use quoted ISO dates and local timestamps. BLOBs use quoted hexadecimal text.
- Column constraints include PRIMARY KEY, INTEGER PRIMARY KEY AUTOINCREMENT, UNIQUE, NOT NULL, literal DEFAULT, REFERENCES parent(column) and simple CHECK (column >= literal). References require a same-type unique key. Foreign keys restrict parent changes. No cascades or composite keys.
- INSERT accepts one VALUES tuple and an optional column list. Omitted fields use defaults. Use DEFAULT, NULL, TRUE and FALSE as unquoted literals.
- SELECT accepts * or a column list, a single WHERE comparison or IS [NOT] NULL, one ORDER BY and LIMIT. NULL sorts first ascending. There are no joins or aggregates yet.
- UPDATE accepts comma-separated literal assignments. UPDATE and DELETE without WHERE target every row. ALTER TABLE supports ADD COLUMN. TRUNCATE TABLE resets the identity sequence. DROP TABLE removes a table.

Example statements to run individually in a fresh database

    CREATE TABLE teams (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE NOT NULL);
    INSERT INTO teams (name) VALUES ('Design');
    CREATE TABLE tasks (name VARCHAR(80) NOT NULL, team INTEGER REFERENCES teams(id), hours DECIMAL CHECK (hours >= 0), done BOOLEAN DEFAULT FALSE);
    INSERT INTO tasks (name, team, hours) VALUES ('Review', 1, 1.5);
    UPDATE tasks SET done = TRUE WHERE team = 1;
    SELECT * FROM tasks WHERE done = TRUE;
    DELETE FROM tasks WHERE done = TRUE;

## Java API

Use a fresh path for this example. Opening an existing database preserves its tables.

```java
import dev.novadb.Column;
import dev.novadb.Database;
import java.nio.file.Path;

class Example {
    public static void main(String[] args) throws Exception {
        var file = Path.of("company.nova");
        try (var db = Database.open(file)) {
            db.createTable("employees",
                new Column("id", Column.Type.INTEGER),
                new Column("name", Column.Type.TEXT));
            db.insert("employees", 1, "Leila");
        }
        try (var db = Database.open(file)) {
            System.out.println(db.rows("employees"));
        }
    }
}
```

## Boundaries

The engine has no runtime dependencies. Database owns the file handle and serializes access. Column and Table enforce schema and row rules. Snapshot handles binary encoding, validation and replacement. SqlEngine returns immutable SqlResult values with column metadata. The terminal shell is a client of this API. Future SQL and UI code should call the public API.

## Storage v2

Opening a v1 file is read-only until the first write. On that write the engine keeps a sibling .v1.bak copy and upgrades the active file. Earlier builds cannot read v2. To recover pre-upgrade data, close the database and copy the backup to a fresh .nova filename. Changes after migration are absent from the backup.

- One local file and one owner. Keep the sibling .lock file in place. The OS releases the lock on close. Use a regular local filesystem with atomic replacement support.
- Names use lowercase ASCII letters, digits and underscores, starting with a letter or underscore. Maximum 63 characters. Each table has 1–256 columns. Values use up to 65,535 modified UTF-8 bytes per encoded field. Existing version 1 columns keep their non-null semantics.
- Big-endian NOVA signature, 32-bit version and table count, then tables in creation order. Each table stores its name, column count, column definitions and constraints, identity sequence, row count and nullable values in row order. Counts occupy four bytes. Values have a presence flag followed by text when present. Strings use Java DataOutput.writeUTF. The last four bytes contain CRC32C of the preceding bytes.
- Each successful mutation writes the entire database to a sibling temporary file, forces its contents and atomically replaces the destination. This costs time proportional to database size. The engine holds all rows in memory and limits the file to 16 MiB. Checksums detect accidental corruption. There is no automatic recovery, multi-statement transaction support or power-loss guarantee.

## Release plan

1. **Embedded storage** — verify schema and row persistence across independent JVMs, reject malformed data and preserve earlier writes on failure.
2. **SQL** — add a tokenizer, parser and execution layer for CREATE TABLE, INSERT and SELECT with WHERE. Test syntax errors and restart behavior through SQL.
3. **Desktop** — connect the JavaFX explorer, SQL editor and results grid to the engine. Support Light and Dark themes. Run queries off the UI thread.
4. **Editing** — deliver UPDATE, DELETE, constraints and table design with UI tests against temporary databases.
5. **Reliability and scale** — design a versioned migration to pages, indexes, transactions and recovery. Test forced termination, restore and concurrent access before use with important data.
6. **Distribution** — package the runtime, verify installation and upgrades on clean Windows machines, and publish compatibility limits.



