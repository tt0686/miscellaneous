DECLARE @dbid       INT
DECLARE @data_total NUMERIC(20,2)
DECLARE @data_free  NUMERIC(20,2)
DECLARE @log_total  NUMERIC(20,2)
DECLARE @log_free   NUMERIC(20,2)

SELECT @dbid = db_id('tempdb')

/* DATA */
SELECT
    @data_total =
        SUM(u.size) / (POWER(2,20) / @@maxpagesize),

    @data_free =
        SUM(curunreservedpgs(u.dbid, u.lstart, u.unreservedpgs))
        / (POWER(2,20) / @@maxpagesize)
FROM master..sysusages u
WHERE u.dbid = @dbid
  AND (u.segmap & 4) = 0

/* TRANSACTION LOG */
SELECT
    @log_total =
        SUM(u.size) / 512.0 * (@@maxpagesize / @@pagesize),

    @log_free =
        lct_admin('logsegment_freepages', @dbid)
        / 512.0 * (@@maxpagesize / @@pagesize)
FROM master..sysusages u
WHERE u.dbid = @dbid
  AND (u.segmap & 4) != 0

/* FINAL RESULT */
SELECT
    @@servername AS INSTANCE,
    'tempdb' AS DB_NAME,

    @data_total AS DATA_MB,
    @data_total - @data_free AS DATA_USED_MB,
    ((@data_total - @data_free) * 100.0)
        / @data_total AS DATA_PERCENT,

    @log_total AS LOG_MB,
    @log_total - @log_free AS LOG_USED_MB,
    ((@log_total - @log_free) * 100.0)
        / @log_total AS LOG_PERCENT,

    @data_total + @log_total AS TOTAL_MB
