import org.apache.poi.ss.usermodel.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Java 17 / SAP Sybase ASE 16 adaptation of the photographed OracleMasker.
 *
 * SETUP
 * Keep your project's Apache POI poi-ooxml and SLF4J dependencies. Add your
 * organisation's SAP jConnect jconn4.jar to the runtime classpath (not Oracle JDBC).
 * No compile-time jConnect classes are used.
 *
 * Environment variables:
 *   ASE_JDBC_URL     jdbc:sybase:Tds:HOST:PORT/DATABASE
 *   ASE_JDBC_USER    database login
 *   ASE_JDBC_PASSWORD
 *   MASKING_SHS_DB_KEY_BASE64  Base64 of at least 32 cryptographically random bytes.
 * Optional:
 *   MASK_EXCEL_PATH  defaults to src/main/resources/fullAnnon.xlsx
 *   ASE_OWNER        defaults to dbo (NOT the login name)
 *   MASK_BATCH_SIZE   defaults to 1000; range 1..5000
 *   MASK_COMMIT_SIZE  defaults to 10000; must be >= MASK_BATCH_SIZE
 *
 * First Excel sheet: column A = owner.table (or table), column B = mask column, column C = primary key column(s).
 * One column per row; repeated table names are grouped. Optional first-row
 * headings: Table / Column, or TABLE_NAME / COLUMN_NAME. Preserve identifier case.
 * Database is selected by JDBC URL; database.owner.table names are not accepted.
 *
 * Run with no arguments to validate only; --test-execute masks exactly one row;
 * --test-execute verifies one row and rolls it back; --execute starts a new full masking run;
 * --resume continues an interrupted full run.
 * --test-checkpoint commits exactly 10 rows of the first table plus its checkpoint, then stops.
 * --test-resume resumes that checkpoint, commits exactly 10 additional rows, then stops again.
 * Example classpath for an existing compiled class plus dependency jars:
 *   java -cp "target/classes;lib/*" SybaseMasker
 *   java -cp "target/classes;lib/*" SybaseMasker --execute
 * On Linux replace the classpath semicolon with a colon. In an IDE, set the
 * environment variables and use --execute as the program argument after validation.
 *
 * BEHAVIOUR / LIMITS
 * - Requires a declared primary key. No Oracle ROWID emulation or schema changes.
 * - PK and declared FK columns cannot be masked by this generic implementation.
 * - Uses bounded keyset pages, closing each SELECT before executing UPDATE batches.
 * - Full execution commits in bounded chunks. MASK_BATCH_SIZE controls each SELECT/UPDATE
 *   page; MASK_COMMIT_SIZE controls the transaction boundary.
 * - A temporary dbo.SHS_MASK_CHECKPOINT table is updated in the SAME transaction as
 *   each data chunk. --resume therefore restarts strictly after the last committed key.
 * - The checkpoint stores a configuration fingerprint and masking-key fingerprint, so
 *   resume refuses a different Excel plan or masking key. The secret key itself is never stored.
 * - This design assumes the restored UAT copy has application writers stopped while masking.
 *   The checkpoint table is dropped automatically only after the complete Excel plan succeeds.
 * - Triggers, check constraints, unique constraints, application-level references
 *   and cross-database relationships need application-specific review. Constraints
 *   stay enabled; collisions/constraint failures roll back the current table.
 * - Keyed deterministic masking is pseudonymisation, not a guarantee of irreversible
 *   anonymisation. Equality/length patterns remain; collisions are possible. Equal
 *   text values get equal masks with the same key. Numeric masks additionally depend
 *   on the target domain. Outputs differ from OracleMasker's Random(hashCode()).
 * - Text uses ASCII alphanumeric replacements of the same Java UTF-16 length;
 *   fixed-width padding returned by JDBC is included. Byte length may differ.
 * - Numeric values respect storage bounds. Decimal scale is retained; signs,
 *   original digit count, business distributions and formatting are not retained.
 * - text/unitext, dates, binary/image, bit and other unsupported types are rejected,
 *   never silently left unchanged. LOBs need a separately tested streaming path.
 * - Validation checks metadata, not data or UPDATE/trigger execution. No live ASE
 *   integration test was available when this class was produced.
 */
public final class SybaseMasker {
    private static final Logger LOG = LoggerFactory.getLogger(SybaseMasker.class);
    private static final String ALPHANUM =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    private static final Set<String> TEXT_TYPES = Set.of(
            "char", "varchar", "nchar", "nvarchar", "unichar", "univarchar");
    private static final Set<String> NUMERIC_TYPES = Set.of(
            "tinyint", "smallint", "int", "bigint", "unsigned smallint",
            "unsigned int", "unsigned bigint", "decimal", "numeric",
            "money", "smallmoney", "real", "float", "double precision");

    private SybaseMasker() { }

    public static void main(String[] args) throws Exception {
        if (args.length > 1 || (args.length == 1
                && !"--execute".equals(args[0])
                && !"--resume".equals(args[0])
                && !"--test-execute".equals(args[0])
                && !"--test-checkpoint".equals(args[0])
                && !"--test-resume".equals(args[0]))) {
            throw new IllegalArgumentException("Usage: SybaseMasker [--test-execute|--test-checkpoint|--test-resume|--execute|--resume]");
        }
        boolean testExecute = args.length == 1 && "--test-execute".equals(args[0]);
        boolean execute = args.length == 1 && "--execute".equals(args[0]);
        boolean resume = args.length == 1 && "--resume".equals(args[0]);
        boolean testCheckpoint = args.length == 1 && "--test-checkpoint".equals(args[0]);
        boolean testResume = args.length == 1 && "--test-resume".equals(args[0]);
        boolean modifiesData = testExecute || testCheckpoint || testResume || execute || resume;
        String excel = env("MASK_EXCEL_PATH", "src/main/resources/fullAnnon.xlsx");
        String owner = env("ASE_OWNER", "dbo");
        int batchSize = Integer.parseInt(env("MASK_BATCH_SIZE", "1000"));
        if (batchSize < 1 || batchSize > 5000) {
            throw new IllegalArgumentException("MASK_BATCH_SIZE must be 1..5000");
        }
        int commitSize = Integer.parseInt(env("MASK_COMMIT_SIZE", "10000"));
        if (commitSize < batchSize) {
            throw new IllegalArgumentException("MASK_COMMIT_SIZE must be >= MASK_BATCH_SIZE");
        }
        Map<TableId, ExcelTableConfig> mapping = readExcelMapping(excel, owner);
        byte[] key = modifiesData ? Base64.getDecoder().decode(required("MASKING_SHS_DB_KEY_BASE64")) : null;
        if (modifiesData && key.length < 32) {
            throw new IllegalArgumentException("Masking key must contain at least 32 random bytes");
        }
        Driver sybaseDriver = (Driver) Class.forName("com.sybase.jdbc4.jdbc.SybDriver")
                .getDeclaredConstructor().newInstance();
        DriverManager.registerDriver(sybaseDriver);
        String url = required("ASE_JDBC_URL");
        if (!url.startsWith("jdbc:sybase:Tds:")) {
            throw new IllegalArgumentException("Expected a SAP jConnect jdbc:sybase:Tds: URL");
        }
        Properties props = new Properties();
        props.setProperty("user", required("ASE_JDBC_USER"));
        props.setProperty("password", required("ASE_JDBC_PASSWORD"));
        props.setProperty("EXECUTE_BATCH_PAST_ERRORS", "false");
        try (Connection conn = DriverManager.getConnection(url, props)) {
            conn.setAutoCommit(true);
            try {
                try (Statement st = conn.createStatement()) {
                    st.execute("set quoted_identifier on");
                    st.execute("set nocount off");
                    st.execute("set rowcount 0");
                    st.execute("set string_rtruncation on");
                }
                String catalog;
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("select db_name()")) {
                    rs.next();
                    catalog = rs.getString(1);
                }
                Map<Integer, String> baseTypes = fetchBaseTypes(conn);
                List<TablePlan> plans = new ArrayList<>();
                // Validate EVERY table before modifying the first one.
                for (Map.Entry<TableId, ExcelTableConfig> entry : mapping.entrySet()) {
                    ExcelTableConfig config = entry.getValue();
                    plans.add(validateTable(conn, catalog, entry.getKey(),
                            config.maskColumns(), config.primaryKeys(), baseTypes));
                }
                LOG.info("Validated {} tables in database {}", plans.size(), catalog);
                if (!modifiesData) {
                    LOG.info("Validation only: no rows updated. Use --test-execute for one row or --execute for full masking.");
                    return;
                }

                if (testExecute) {
                    conn.setAutoCommit(false);
                    TablePlan plan = plans.get(0);
                    testExecuteOneRow(conn, plan, key);
                    conn.rollback();
                    LOG.info("TEST EXECUTE verified exactly 1 row in {} and then rolled it back. No data was kept.",
                            plan.table.sql());
                    return;
                }

                String configHash = configurationFingerprint(plans);
                String keyHash = keyFingerprint(key);
                // Keep autocommit ON for checkpoint-table DDL. ASE does not allow CREATE TABLE
                // in the explicit multi-statement transaction used for masking.
                RunCheckpoint run = (resume || testResume)
                        ? loadAndValidateRun(conn, configHash, keyHash)
                        : createFreshRun(conn, configHash, keyHash);
                conn.setAutoCommit(false);

                if (testCheckpoint) {
                    TablePlan plan = plans.get(0);
                    testCheckpointTenRows(conn, run.runId(), plan, key);
                    LOG.info("TEST CHECKPOINT intentionally stopped after 10 committed rows in {}. "
                                    + "Checkpoint table {} was intentionally kept. Next inspect it, then use --test-resume.",
                            plan.table.sql(), CHECKPOINT_TABLE);
                    return;
                }

                if (testResume) {
                    TablePlan plan = plans.get(0);
                    testResumeTenRows(conn, run.runId(), plan, key);
                    LOG.info("TEST RESUME intentionally stopped after committing 10 additional rows in {}. "
                                    + "Checkpoint table {} was intentionally kept for inspection.",
                            plan.table.sql(), CHECKPOINT_TABLE);
                    return;
                }

                for (TablePlan plan : plans) {
                    TableCheckpoint checkpoint = loadTableCheckpoint(conn, run.runId(), plan.table);
                    if (checkpoint != null && "COMPLETE".equals(checkpoint.status())) {
                        LOG.info("RESUME: {} already completed; skipping it.", plan.table.sql());
                        continue;
                    }
                    List<Object> lastCommittedKey = checkpoint == null || checkpoint.lastKeyBase64() == null
                            ? null : decodeCheckpointKey(checkpoint.lastKeyBase64());
                    long alreadyCommitted = checkpoint == null ? 0 : checkpoint.rowsCommitted();
                    long total = processTable(conn, run.runId(), plan, batchSize, commitSize,
                            key, lastCommittedKey, alreadyCommitted);
                    markTableComplete(conn, run.runId(), plan.table, total, lastCommittedKeyForTable(conn, run.runId(), plan.table));
                    conn.commit();
                    LOG.info("Completed {} with {} committed row updates", plan.table.sql(), total);
                }

                conn.commit();
                conn.setAutoCommit(true);
                dropCheckpointTable(conn);
                LOG.info("Masking completed for all configured tables. Checkpoint table dropped.");
            } catch (Exception failure) {
                try {
                    if (!conn.getAutoCommit()) conn.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                LOG.error("Run failed; rollback attempted for current table. Earlier commits remain.");
                throw failure; // Non-zero exit status; do not report success after an error.
            }
        } finally {
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }

    // 1) Excel mapping. No uppercasing: ASE may use a case-sensitive sort order.
    static Map<TableId, ExcelTableConfig> readExcelMapping(String path, String defaultOwner)
            throws IOException {
        Map<TableId, Set<String>> masks = new LinkedHashMap<>();
        Map<TableId, List<String>> keys = new LinkedHashMap<>();
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (InputStream in = new FileInputStream(path);
             Workbook workbook = WorkbookFactory.create(in)) {
            if (workbook.getNumberOfSheets() == 0) throw new IOException("Workbook has no sheets");
            boolean first = true;
            for (Row row : workbook.getSheetAt(0)) {
                String table = getCellString(row.getCell(0), formatter);
                String column = getCellString(row.getCell(1), formatter);
                String pkCell = getCellString(row.getCell(2), formatter);
                if (table.isEmpty() && column.isEmpty() && pkCell.isEmpty()) continue;
                if (first && (table.equalsIgnoreCase("table") || table.equalsIgnoreCase("table_name"))) {
                    first = false;
                    continue;
                }
                first = false;
                if (table.isEmpty() || column.isEmpty() || pkCell.isEmpty()) {
                    throw new IOException("Missing table/column/primary key at Excel row " + (row.getRowNum() + 1));
                }
                String[] parts = table.split("\\.", -1);
                if (parts.length > 2) throw new IOException("Use table or owner.table: " + table);
                TableId id = new TableId(parts.length == 2 ? parts[0].trim() : defaultOwner,
                        parts[parts.length - 1].trim());
                id.sql();
                quote(column);
                masks.computeIfAbsent(id, ignored -> new LinkedHashSet<>()).add(column);

                List<String> excelPk = Arrays.stream(pkCell.split(","))
                        .map(String::trim).filter(v -> !v.isEmpty()).collect(Collectors.toList());
                if (excelPk.isEmpty()) throw new IOException("Missing primary key at Excel row " + (row.getRowNum() + 1));
                excelPk.forEach(SybaseMasker::quote);
                List<String> existing = keys.putIfAbsent(id, new ArrayList<>(excelPk));
                if (existing != null && !existing.equals(excelPk)) {
                    throw new IOException("Different primary keys specified for table " + table);
                }
            }
        }
        if (masks.isEmpty()) throw new IOException("Excel mapping is empty");
        Map<TableId, ExcelTableConfig> result = new LinkedHashMap<>();
        for (Map.Entry<TableId, Set<String>> entry : masks.entrySet()) {
            result.put(entry.getKey(), new ExcelTableConfig(entry.getValue(), keys.get(entry.getKey())));
        }
        return result;
    }

    private static String getCellString(Cell cell, DataFormatter formatter) throws IOException {
        if (cell == null) return "";
        if (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR) {
            throw new IOException("Mapping must contain literal table/column names, not formulas/errors");
        }
        return formatter.formatCellValue(cell).trim();
    }

    // Resolve ASE user-defined aliases through their storage type in systypes.
    private static Map<Integer, String> fetchBaseTypes(Connection conn) throws SQLException {
        Map<Integer, String> types = new HashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select type, name from dbo.systypes order by usertype")) {
            while (rs.next()) {
                String name = rs.getString(2).trim().toLowerCase(Locale.ROOT);
                if (TEXT_TYPES.contains(name) || NUMERIC_TYPES.contains(name)) {
                    types.putIfAbsent(rs.getInt(1), name);
                }
            }
        }
        return types;
    }

    // 2) Metadata and keys. All catalog reads stay in the URL's current database.
    private static TablePlan validateTable(Connection conn, String catalog, TableId table,
                                           Set<String> requested, List<String> excelPk,
                                           Map<Integer, String> baseTypes) throws SQLException {
        Map<String, ColumnMeta> all = fetchColumnMetadata(conn, table, baseTypes);
        if (all.isEmpty()) throw new SQLException("Table not found/visible: " + table.sql());

        for (String name : excelPk) {
            if (!all.containsKey(name)) {
                throw new SQLException("Excel primary key column does not exist: " + table.sql() + "." + name);
            }
        }

        List<String> databasePk = fetchPrimaryKeyColumns(conn, catalog, table);
        List<String> pk;
        if (!databasePk.isEmpty()) {
            if (!databasePk.equals(excelPk)) {
                throw new SQLException("Primary key mismatch for " + table.sql()
                        + ". Database PK = " + databasePk + ", Excel PK = " + excelPk);
            }
            pk = databasePk;
            LOG.info("Primary key confirmed by database and Excel for {}: {}", table.sql(), pk);
        } else {
            pk = new ArrayList<>(excelPk);
            LOG.info("No declared primary key found in ASE for {}. Using Excel primary key: {}",
                    table.sql(), pk);
            validateExcelPrimaryKeyData(conn, table, pk);
        }

        Set<String> protectedColumns = new HashSet<>(pk);
        DatabaseMetaData db = conn.getMetaData();
        try (ResultSet rs = db.getImportedKeys(catalog, table.owner, table.name)) {
            while (rs.next()) protectedColumns.add(rs.getString("FKCOLUMN_NAME"));
        }
        try (ResultSet rs = db.getExportedKeys(catalog, table.owner, table.name)) {
            while (rs.next()) protectedColumns.add(rs.getString("PKCOLUMN_NAME"));
        }
        List<ColumnMeta> masks = new ArrayList<>();
        for (String name : requested) {
            ColumnMeta meta = all.get(name);
            if (meta == null) throw new SQLException("Unknown column (check case): " + table.sql() + "." + name);
            if (protectedColumns.contains(name)) {
                throw new SQLException("PK/FK column needs coordinated masking: " + table.sql() + "." + name);
            }
            if ((meta.status & 128) != 0 || (meta.status2 & (16 | 32 | 64 | 128)) != 0) {
                throw new SQLException("Identity/computed/encrypted column is not supported: " + name);
            }
            if (!TEXT_TYPES.contains(meta.dataType) && !NUMERIC_TYPES.contains(meta.dataType)) {
                throw new SQLException("Unsupported datatype " + meta.declaredType + " for " + table.sql() + "." + name);
            }
            if (NUMERIC_TYPES.contains(meta.dataType)) numericDomain(meta); // Validate precision/scale.
            masks.add(meta);
        }
        LOG.info("Validated {}: primary key {}, mask columns {}", table.sql(), pk, requested);
        return new TablePlan(table, pk, masks);
    }

    private static Map<String, ColumnMeta> fetchColumnMetadata(Connection conn, TableId table,
                                                              Map<Integer, String> baseTypes)
            throws SQLException {
        String sql = """
                select c.name, t.name, c.type, c.prec, c.scale, c.status, c.status2
                from dbo.sysobjects o
                join dbo.sysusers u on u.uid = o.uid
                join dbo.syscolumns c on c.id = o.id
                join dbo.systypes t on t.usertype = c.usertype
                where o.type = 'U' and u.name = ? and o.name = ?
                order by c.colid
                """;
        Map<String, ColumnMeta> result = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, table.owner);
            ps.setString(2, table.name);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    String declared = rs.getString(2).trim().toLowerCase(Locale.ROOT);
                    String base = TEXT_TYPES.contains(declared) || NUMERIC_TYPES.contains(declared)
                            ? declared : baseTypes.getOrDefault(rs.getInt(3), declared);
                    result.put(name, new ColumnMeta(name, declared, base,
                            rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(7)));
                }
            }
        }
        return result;
    }

    private static List<String> fetchPrimaryKeyColumns(Connection conn, String catalog, TableId table)
            throws SQLException {
        SortedMap<Integer, String> columns = new TreeMap<>();
        try (ResultSet rs = conn.getMetaData().getPrimaryKeys(catalog, table.owner, table.name)) {
            while (rs.next()) columns.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME"));
        }
        return new ArrayList<>(columns.values());
    }

    private static void validateExcelPrimaryKeyData(Connection conn, TableId table, List<String> pk)
            throws SQLException {
        String nullWhere = pk.stream().map(c -> quote(c) + " is null").collect(Collectors.joining(" or "));
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("select top 1 1 from " + table.sql() + " where " + nullWhere)) {
            if (rs.next()) throw new SQLException("Excel primary key contains NULL values for " + table.sql() + ": " + pk);
        }

        String cols = joinQuoted(pk);
        String duplicateSql = "select top 1 " + cols + " from " + table.sql()
                + " group by " + cols + " having count(*) > 1";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(duplicateSql)) {
            if (rs.next()) throw new SQLException("Excel primary key is not unique for " + table.sql() + ": " + pk);
        }
        LOG.info("Excel primary key is non-null and unique for {}: {}", table.sql(), pk);
    }

    // 3) Table processing. No live streaming SELECT is held open during UPDATE.
    private static void testExecuteOneRow(Connection conn, TablePlan plan, byte[] key)
            throws SQLException {
        lockTable(conn, plan.table);
        List<Map<String, Object>> rows = readPage(conn, plan, 1, null);
        if (rows.isEmpty()) throw new SQLException("Cannot test execute: table is empty: " + plan.table.sql());

        Map<String, Object> row = rows.get(0);
        Map<String, Object> expected = new LinkedHashMap<>();
        for (ColumnMeta meta : plan.masks) {
            expected.put(meta.columnName, maskValue(row.get(meta.columnName), meta, key));
        }

        executeBatchUpdate(conn, plan, rows, key);
        verifyUpdatedRow(conn, plan, row, expected);
        LOG.info("TEST EXECUTE verified one row in {} using PK columns {} and mask columns {}",
                plan.table.sql(), plan.pk, plan.masks.stream().map(ColumnMeta::columnName).toList());
    }

    private static void verifyUpdatedRow(Connection conn, TablePlan plan, Map<String, Object> originalRow,
                                         Map<String, Object> expected) throws SQLException {
        String where = plan.pk.stream().map(p -> quote(p) + " = ?").collect(Collectors.joining(" and "));
        String columns = plan.masks.stream().map(m -> quote(m.columnName)).collect(Collectors.joining(", "));
        String sql = "select " + columns + " from " + plan.table.sql() + " where " + where;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int i = 1;
            for (String pk : plan.pk) ps.setObject(i++, originalRow.get(pk));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new SQLException("Updated test row could not be read back from " + plan.table.sql());
                int col = 1;
                for (ColumnMeta meta : plan.masks) {
                    Object actual = TEXT_TYPES.contains(meta.dataType) ? rs.getString(col++) : rs.getBigDecimal(col++);
                    Object wanted = expected.get(meta.columnName);
                    if (!Objects.equals(actual, wanted)) {
                        throw new SQLException("Read-back verification failed for " + plan.table.sql() + "." + meta.columnName);
                    }
                }
                if (rs.next()) throw new SQLException("Test PK matched more than one row in " + plan.table.sql());
            }
        }
    }

    private static long processTable(Connection conn, String runId, TablePlan plan,
                                     int batchSize, int commitSize, byte[] key,
                                     List<Object> resumeKey, long alreadyCommitted)
            throws SQLException, IOException, ClassNotFoundException {
        List<Object> lastKey = resumeKey;
        long total = alreadyCommitted;
        int rowsInTransaction = 0;

        if (resumeKey != null) {
            LOG.info("RESUME: {} from committed key {} after {} rows", plan.table.sql(), resumeKey, total);
        }

        while (true) {
            int pageSize = Math.min(batchSize, commitSize - rowsInTransaction);
            List<Map<String, Object>> rows = readPage(conn, plan, pageSize, lastKey);
            if (rows.isEmpty()) {
                if (rowsInTransaction > 0) {
                    saveCheckpoint(conn, runId, plan.table, lastKey, total, "IN_PROGRESS");
                    conn.commit();
                    LOG.info("Committed final chunk for {} through key {}; total {} rows",
                            plan.table.sql(), lastKey, total);
                }
                return total;
            }

            executeBatchUpdate(conn, plan, rows, key);
            Map<String, Object> last = rows.get(rows.size() - 1);
            lastKey = plan.pk.stream().map(last::get).collect(Collectors.toList());
            total += rows.size();
            rowsInTransaction += rows.size();
            LOG.info("Processed {} rows in {} ({} rows in current transaction)",
                    total, plan.table.sql(), rowsInTransaction);

            if (rowsInTransaction >= commitSize) {
                saveCheckpoint(conn, runId, plan.table, lastKey, total, "IN_PROGRESS");
                conn.commit();
                LOG.info("Committed chunk for {} through key {}; total {} rows",
                        plan.table.sql(), lastKey, total);
                rowsInTransaction = 0;
            }
        }
    }

    private static void testCheckpointTenRows(Connection conn, String runId, TablePlan plan, byte[] key)
            throws SQLException, IOException {
        final int testRows = 10;
        List<Map<String, Object>> rows = readPage(conn, plan, testRows, null);
        if (rows.size() < testRows) {
            throw new SQLException("Cannot test checkpoint: " + plan.table.sql()
                    + " contains only " + rows.size() + " rows; at least " + testRows + " are required");
        }

        executeBatchUpdate(conn, plan, rows, key);
        Map<String, Object> last = rows.get(rows.size() - 1);
        List<Object> lastKey = plan.pk.stream().map(last::get).collect(Collectors.toList());

        // The data changes and checkpoint are deliberately committed in the SAME transaction.
        saveCheckpoint(conn, runId, plan.table, lastKey, testRows, "IN_PROGRESS");
        conn.commit();
        LOG.info("TEST CHECKPOINT committed {} rows in {} through key {} and atomically saved the checkpoint.",
                testRows, plan.table.sql(), lastKey);
    }

    private static void testResumeTenRows(Connection conn, String runId, TablePlan plan, byte[] key)
            throws SQLException, IOException, ClassNotFoundException {
        final int testRows = 10;
        TableCheckpoint checkpoint = loadTableCheckpoint(conn, runId, plan.table);
        if (checkpoint == null || checkpoint.lastKeyBase64() == null) {
            throw new SQLException("Cannot test resume: no committed table checkpoint exists for "
                    + plan.table.sql() + ". Run --test-checkpoint first.");
        }
        if ("COMPLETE".equals(checkpoint.status())) {
            throw new SQLException("Cannot test resume: checkpoint for " + plan.table.sql() + " is already COMPLETE");
        }

        List<Object> previousKey = decodeCheckpointKey(checkpoint.lastKeyBase64());
        long previousTotal = checkpoint.rowsCommitted();
        List<Map<String, Object>> rows = readPage(conn, plan, testRows, previousKey);
        if (rows.isEmpty()) {
            throw new SQLException("Cannot test resume: no rows exist after committed key " + previousKey
                    + " in " + plan.table.sql());
        }

        executeBatchUpdate(conn, plan, rows, key);
        Map<String, Object> last = rows.get(rows.size() - 1);
        List<Object> lastKey = plan.pk.stream().map(last::get).collect(Collectors.toList());
        long newTotal = previousTotal + rows.size();

        // The additional data changes and the advanced checkpoint are committed atomically.
        saveCheckpoint(conn, runId, plan.table, lastKey, newTotal, "IN_PROGRESS");
        conn.commit();
        LOG.info("TEST RESUME started strictly after key {}, committed {} additional rows in {} "
                        + "through key {}; checkpoint total is now {}.",
                previousKey, rows.size(), plan.table.sql(), lastKey, newTotal);
    }

    private static final String CHECKPOINT_TABLE = "dbo.SHS_MASK_CHECKPOINT";

    private static RunCheckpoint createFreshRun(Connection conn, String configHash, String keyHash)
            throws SQLException {
        if (checkpointTableExists(conn)) {
            throw new SQLException("Checkpoint table " + CHECKPOINT_TABLE
                    + " already exists. This may be an interrupted run. Use --resume; do not start --execute blindly.");
        }
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("create table " + CHECKPOINT_TABLE + " ("
                    + "RUN_ID varchar(36) not null, "
                    + "CONFIG_HASH varchar(64) not null, "
                    + "KEY_HASH varchar(64) not null, "
                    + "TABLE_OWNER varchar(255) null, "
                    + "TABLE_NAME varchar(255) null, "
                    + "STATUS varchar(20) not null, "
                    + "LAST_KEY varchar(4000) null, "
                    + "ROWS_COMMITTED bigint not null, "
                    + "UPDATED_AT datetime not null)");
        }
        String runId = UUID.randomUUID().toString();
        try (PreparedStatement ps = conn.prepareStatement("insert into " + CHECKPOINT_TABLE
                + " (RUN_ID, CONFIG_HASH, KEY_HASH, TABLE_OWNER, TABLE_NAME, STATUS, LAST_KEY, ROWS_COMMITTED, UPDATED_AT)"
                + " values (?, ?, ?, null, null, 'RUNNING', null, 0, getdate())")) {
            ps.setString(1, runId);
            ps.setString(2, configHash);
            ps.setString(3, keyHash);
            ps.executeUpdate();
        }
        LOG.info("Created masking checkpoint run {}", runId);
        return new RunCheckpoint(runId, configHash, keyHash);
    }

    private static RunCheckpoint loadAndValidateRun(Connection conn, String configHash, String keyHash)
            throws SQLException {
        if (!checkpointTableExists(conn)) {
            throw new SQLException("No checkpoint table exists. --resume can only continue an interrupted --execute run.");
        }
        String sql = "select RUN_ID, CONFIG_HASH, KEY_HASH from " + CHECKPOINT_TABLE
                + " where TABLE_OWNER is null and TABLE_NAME is null";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            if (!rs.next()) throw new SQLException("Checkpoint table exists but run metadata is missing");
            RunCheckpoint run = new RunCheckpoint(rs.getString(1), rs.getString(2), rs.getString(3));
            if (rs.next()) throw new SQLException("Checkpoint table contains multiple run metadata rows");
            if (!run.configHash().equals(configHash)) {
                throw new SQLException("Checkpoint configuration does not match the current Excel/table plan. Refusing resume.");
            }
            if (!run.keyHash().equals(keyHash)) {
                throw new SQLException("MASKING_SHS_DB_KEY_BASE64 does not match the key used by the interrupted run. Refusing resume.");
            }
            LOG.info("Validated checkpoint run {} for resume", run.runId());
            return run;
        }
    }

    private static boolean checkpointTableExists(Connection conn) throws SQLException {
        String sql = "select top 1 1 from dbo.sysobjects o join dbo.sysusers u on u.uid=o.uid "
                + "where o.type='U' and u.name='dbo' and o.name='SHS_MASK_CHECKPOINT'";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next();
        }
    }

    private static TableCheckpoint loadTableCheckpoint(Connection conn, String runId, TableId table)
            throws SQLException {
        String sql = "select STATUS, LAST_KEY, ROWS_COMMITTED from " + CHECKPOINT_TABLE
                + " where RUN_ID=? and TABLE_OWNER=? and TABLE_NAME=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, runId);
            ps.setString(2, table.owner);
            ps.setString(3, table.name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                TableCheckpoint cp = new TableCheckpoint(rs.getString(1), rs.getString(2), rs.getLong(3));
                if (rs.next()) throw new SQLException("Duplicate checkpoint rows for " + table.sql());
                return cp;
            }
        }
    }

    private static void saveCheckpoint(Connection conn, String runId, TableId table,
                                       List<Object> lastKey, long rowsCommitted, String status)
            throws SQLException, IOException {
        String encoded = lastKey == null ? null : encodeCheckpointKey(lastKey);
        if (encoded != null && encoded.length() > 4000) {
            throw new IOException("Serialized checkpoint key is too large for " + CHECKPOINT_TABLE
                    + ".LAST_KEY (" + encoded.length() + " characters)");
        }
        TableCheckpoint existing = loadTableCheckpoint(conn, runId, table);
        if (existing == null) {
            String sql = "insert into " + CHECKPOINT_TABLE
                    + " (RUN_ID, CONFIG_HASH, KEY_HASH, TABLE_OWNER, TABLE_NAME, STATUS, LAST_KEY, ROWS_COMMITTED, UPDATED_AT)"
                    + " select RUN_ID, CONFIG_HASH, KEY_HASH, ?, ?, ?, ?, ?, getdate() from " + CHECKPOINT_TABLE
                    + " where RUN_ID=? and TABLE_OWNER is null and TABLE_NAME is null";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, table.owner);
                ps.setString(2, table.name);
                ps.setString(3, status);
                ps.setString(4, encoded);
                ps.setLong(5, rowsCommitted);
                ps.setString(6, runId);
                if (ps.executeUpdate() != 1) throw new SQLException("Could not insert checkpoint for " + table.sql());
            }
        } else {
            String sql = "update " + CHECKPOINT_TABLE
                    + " set STATUS=?, LAST_KEY=?, ROWS_COMMITTED=?, UPDATED_AT=getdate()"
                    + " where RUN_ID=? and TABLE_OWNER=? and TABLE_NAME=?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, status);
                ps.setString(2, encoded);
                ps.setLong(3, rowsCommitted);
                ps.setString(4, runId);
                ps.setString(5, table.owner);
                ps.setString(6, table.name);
                if (ps.executeUpdate() != 1) throw new SQLException("Could not update checkpoint for " + table.sql());
            }
        }
    }

    private static void markTableComplete(Connection conn, String runId, TableId table,
                                          long rowsCommitted, List<Object> lastKey)
            throws SQLException, IOException {
        saveCheckpoint(conn, runId, table, lastKey, rowsCommitted, "COMPLETE");
    }

    private static List<Object> lastCommittedKeyForTable(Connection conn, String runId, TableId table)
            throws SQLException, IOException, ClassNotFoundException {
        TableCheckpoint cp = loadTableCheckpoint(conn, runId, table);
        return cp == null || cp.lastKeyBase64() == null ? null : decodeCheckpointKey(cp.lastKeyBase64());
    }

    private static String encodeCheckpointKey(List<Object> key) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(new ArrayList<>(key));
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    @SuppressWarnings("unchecked")
    private static List<Object> decodeCheckpointKey(String encoded)
            throws IOException, ClassNotFoundException {
        byte[] bytes = Base64.getDecoder().decode(encoded);
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            Object value = in.readObject();
            if (!(value instanceof ArrayList<?> list)) {
                throw new IOException("Invalid checkpoint key payload");
            }
            return new ArrayList<>((List<Object>) list);
        }
    }

    private static String configurationFingerprint(List<TablePlan> plans) {
        StringBuilder canonical = new StringBuilder();
        for (TablePlan plan : plans) {
            canonical.append(plan.table.owner).append('.').append(plan.table.name).append('|');
            canonical.append(String.join(",", plan.pk)).append('|');
            canonical.append(plan.masks.stream().map(ColumnMeta::columnName).collect(Collectors.joining(","))).append('\n');
        }
        return sha256Hex(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String keyFingerprint(byte[] key) {
        return sha256Hex(key);
    }

    private static String sha256Hex(byte[] input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void dropCheckpointTable(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("drop table " + CHECKPOINT_TABLE);
        }
    }

    private static void lockTable(Connection conn, TableId table) throws SQLException {
        // ASE lock timeout can be informational rather than a thrown SQLException.
        // Capture @@error immediately, and consume the full JDBC result sequence.
        String sql = "lock table " + table.sql() + " in exclusive mode nowait\nselect @@error";
        try (Statement st = conn.createStatement()) {
            boolean result = st.execute(sql);
            Integer lockError = null;
            while (true) {
                if (result) {
                    try (ResultSet rs = st.getResultSet()) {
                        if (rs.next()) lockError = rs.getInt(1);
                    }
                } else if (st.getUpdateCount() == -1) break;
                result = st.getMoreResults();
            }
            if (lockError == null || lockError != 0) {
                throw new SQLException("Could not verify exclusive lock for " + table.sql()
                        + " (ASE error " + lockError + ")");
            }
        }
    }

    static String buildSelectSql(TablePlan plan, int size, boolean hasLastKey) {
        List<String> columns = new ArrayList<>(plan.pk);
        plan.masks.forEach(meta -> columns.add(meta.columnName));
        String sql = "select top " + size + " " + joinQuoted(columns) + " from " + plan.table.sql();
        if (hasLastKey) {
            List<String> alternatives = new ArrayList<>();
            for (int i = 0; i < plan.pk.size(); i++) {
                List<String> parts = new ArrayList<>();
                for (int j = 0; j < i; j++) parts.add(quote(plan.pk.get(j)) + " = ?");
                parts.add(quote(plan.pk.get(i)) + " > ?");
                alternatives.add("(" + String.join(" and ", parts) + ")");
            }
            sql += " where " + String.join(" or ", alternatives);
        }
        return sql + " order by " + joinQuoted(plan.pk);
    }

    private static List<Map<String, Object>> readPage(Connection conn, TablePlan plan, int size,
                                                    List<Object> lastKey) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>(size);
        try (PreparedStatement ps = conn.prepareStatement(buildSelectSql(plan, size, lastKey != null))) {
            if (lastKey != null) {
                int index = 1;
                for (int i = 0; i < plan.pk.size(); i++) {
                    for (int j = 0; j <= i; j++) ps.setObject(index++, lastKey.get(j));
                }
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    int index = 1;
                    for (String pk : plan.pk) {
                        Object value = rs.getObject(index++);
                        if (value == null) throw new SQLException("NULL primary key in " + plan.table.sql());
                        row.put(pk, value);
                    }
                    for (ColumnMeta meta : plan.masks) {
                        Object value = TEXT_TYPES.contains(meta.dataType)
                                ? rs.getString(index++) : rs.getBigDecimal(index++);
                        row.put(meta.columnName, value);
                    }
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    private static void executeBatchUpdate(Connection conn, TablePlan plan,
                                           List<Map<String, Object>> rows, byte[] key) throws SQLException {
        String set = plan.masks.stream().map(m -> quote(m.columnName) + " = ?")
                .collect(Collectors.joining(", "));
        String where = plan.pk.stream().map(p -> quote(p) + " = ?")
                .collect(Collectors.joining(" and "));
        try (PreparedStatement ps = conn.prepareStatement(
                "update " + plan.table.sql() + " set " + set + " where " + where)) {
            for (Map<String, Object> row : rows) {
                int index = 1;
                for (ColumnMeta meta : plan.masks) {
                    Object value = maskValue(row.get(meta.columnName), meta, key);
                    if (TEXT_TYPES.contains(meta.dataType)) {
                        // jConnect handles Unicode conversion for unichar/univarchar.
                        ps.setString(index++, (String) value);
                    } else {
                        ps.setBigDecimal(index++, (BigDecimal) value);
                    }
                }
                for (String pk : plan.pk) ps.setObject(index++, row.get(pk));
                ps.addBatch();
            }
            int[] counts = ps.executeBatch();
            if (counts.length != rows.size()) throw new SQLException("Incomplete batch result");
            for (int count : counts) {
                // Strictly require one matched row, including rejection of SUCCESS_NO_INFO.
                if (count != 1) throw new SQLException("Expected one row per UPDATE; JDBC returned " + count);
            }
        }
    }

    // 4) Deterministic masks. HMAC counter output avoids java.util.Random(hashCode()).
    static Object maskValue(Object original, ColumnMeta meta, byte[] key) {
        if (original == null) return null;
        if (TEXT_TYPES.contains(meta.dataType)) return maskText(original.toString(), key);
        if (NUMERIC_TYPES.contains(meta.dataType)) {
            return maskNumber(new BigDecimal(original.toString()), meta, key);
        }
        throw new IllegalArgumentException("Unsupported datatype: " + meta.dataType);
    }

    static String maskText(String source, byte[] key) {
        MaskStream stream = new MaskStream(key, "text", source);
        StringBuilder result = new StringBuilder(source.length());
        while (result.length() < source.length()) {
            int b = stream.nextByte();
            if (b < 248) result.append(ALPHANUM.charAt(b % ALPHANUM.length()));
        }
        return result.toString();
    }

    static BigDecimal maskNumber(BigDecimal source, ColumnMeta meta, byte[] key) {
        NumericDomain d = numericDomain(meta);
        String domain = "number:" + d.minimum + ":" + d.maximum + ":" + d.scale;
        MaskStream stream = new MaskStream(key, domain, source.stripTrailingZeros().toPlainString());
        BigInteger width = d.maximum.subtract(d.minimum).add(BigInteger.ONE);
        int bits = width.bitLength();
        byte[] candidate = new byte[(bits + 7) / 8];
        BigInteger value;
        do {
            for (int i = 0; i < candidate.length; i++) candidate[i] = (byte) stream.nextByte();
            candidate[0] &= (byte) (255 >>> (candidate.length * 8 - bits));
            value = new BigInteger(1, candidate);
        } while (value.compareTo(width) >= 0);
        return new BigDecimal(value.add(d.minimum), d.scale);
    }

    static NumericDomain numericDomain(ColumnMeta meta) {
        return switch (meta.dataType) {
            case "tinyint" -> integerDomain(8, true, 0);
            case "smallint" -> integerDomain(16, false, 0);
            case "int" -> integerDomain(32, false, 0);
            case "bigint" -> integerDomain(64, false, 0);
            case "unsigned smallint" -> integerDomain(16, true, 0);
            case "unsigned int" -> integerDomain(32, true, 0);
            case "unsigned bigint" -> integerDomain(64, true, 0);
            case "smallmoney" -> integerDomain(32, false, 4);
            case "money" -> integerDomain(64, false, 4);
            case "numeric", "decimal" -> {
                if (meta.precision < 1 || meta.precision > 38 || meta.scale < 0 || meta.scale > meta.precision) {
                    throw new IllegalArgumentException("Invalid precision/scale for " + meta.columnName);
                }
                BigInteger max = BigInteger.TEN.pow(meta.precision).subtract(BigInteger.ONE);
                yield new NumericDomain(max.negate(), max, meta.scale);
            }
            // Approximate types have no decimal scale contract. Use a documented finite
            // replacement range [-1,000,000, +1,000,000], with 4 decimal places before
            // ASE float/real rounding, rather than risk NaN/infinity/overflow.
            case "float", "real", "double precision" ->
                    new NumericDomain(new BigInteger("-10000000000"), new BigInteger("10000000000"), 4);
            default -> throw new IllegalArgumentException("Unsupported numeric type: " + meta.dataType);
        };
    }

    private static NumericDomain integerDomain(int bits, boolean unsigned, int scale) {
        BigInteger limit = BigInteger.ONE.shiftLeft(unsigned ? bits : bits - 1);
        return new NumericDomain(unsigned ? BigInteger.ZERO : limit.negate(),
                limit.subtract(BigInteger.ONE), scale);
    }

    private static final class MaskStream {
        private final Mac mac;
        private final byte[] input;
        private byte[] block = new byte[0];
        private int position;
        private int counter;

        MaskStream(byte[] key, String domain, String source) {
            try {
                mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key, "HmacSHA256"));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("HmacSHA256 unavailable", e);
            }
            byte[] prefix = domain.getBytes(StandardCharsets.UTF_8);
            byte[] value = source.getBytes(StandardCharsets.UTF_8);
            input = ByteBuffer.allocate(8 + prefix.length + value.length)
                    .putInt(prefix.length).put(prefix).putInt(value.length).put(value).array();
        }

        int nextByte() {
            if (position == block.length) {
                mac.update(input);
                block = mac.doFinal(ByteBuffer.allocate(4).putInt(counter++).array());
                position = 0;
            }
            return block[position++] & 255;
        }
    }

    private static String joinQuoted(Collection<String> names) {
        return names.stream().map(SybaseMasker::quote).collect(Collectors.joining(", "));
    }

    static String quote(String name) {
        // Conservative support for ordinary names; fail rather than interpolate arbitrary SQL.
        if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_$#]{0,254}")) {
            throw new IllegalArgumentException("Unsupported identifier: " + name);
        }
        return "\"" + name + "\"";
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("Set " + name);
        return value;
    }

    record TableId(String owner, String name) {
        String sql() { return quote(owner) + "." + quote(name); }
    }

    record ColumnMeta(String columnName, String declaredType, String dataType,
                      int precision, int scale, int status, int status2) { }

    record ExcelTableConfig(Set<String> maskColumns, List<String> primaryKeys) { }
    record TablePlan(TableId table, List<String> pk, List<ColumnMeta> masks) { }
    record RunCheckpoint(String runId, String configHash, String keyHash) { }
    record TableCheckpoint(String status, String lastKeyBase64, long rowsCommitted) { }

    record NumericDomain(BigInteger minimum, BigInteger maximum, int scale) { }
}
