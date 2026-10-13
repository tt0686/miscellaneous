DECLARE @dbid       INT
DECLARE @data_total FLOAT
DECLARE @data_free  FLOAT
DECLARE @log_total  FLOAT
DECLARE @log_free   FLOAT

SELECT @dbid = db_id('tempdb')

/* ---------- DATA SPACE ---------- */

SELECT
    @data_total =
        CONVERT(FLOAT, SUM(u.size))
        * @@maxpagesize / 1048576.0,

    @data_free =
        CONVERT(FLOAT,
            SUM(curunreservedpgs(
                u.dbid,
                u.lstart,
                u.unreservedpgs
            ))
        ) * @@maxpagesize / 1048576.0
FROM master..sysusages u
WHERE u.dbid = @dbid
  AND u.segmap <> 4


/* ---------- TRANSACTION LOG ---------- */

SELECT
    @log_total =
        SUM(u.size) / 512.0
        * (@@maxpagesize / @@pagesize)
FROM master..sysusages u
WHERE u.dbid = @dbid
  AND (u.segmap & 4) != 0

SELECT
    @log_free =
        lct_admin('logsegment_freepages', @dbid)
        / 512.0
        * (@@maxpagesize / @@pagesize)


/* ---------- FINAL RESULT ---------- */

SELECT
    @@servername AS INSTANCE,
    'tempdb' AS DB_NAME,

    CONVERT(NUMERIC(12,2), @data_total) AS DATA_MB,
    CONVERT(NUMERIC(12,2), @data_total - @data_free) AS DATA_USED_MB,
    CONVERT(NUMERIC(8,2),
        ((@data_total - @data_free) * 100.0) / @data_total
    ) AS DATA_PERCENT,

    CONVERT(NUMERIC(12,2), @log_total) AS LOG_MB,
    CONVERT(NUMERIC(12,2), @log_total - @log_free) AS LOG_USED_MB,
    CONVERT(NUMERIC(8,2),
        ((@log_total - @log_free) * 100.0) / @log_total
    ) AS LOG_PERCENT,

    CONVERT(NUMERIC(12,2),
        @data_total + @log_total
    ) AS TOTAL_MB
