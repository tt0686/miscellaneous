/* ==============================================
   SYBASE ASE 16 - UAT DUPLICATE PURGE
   Table: ASHS_AUDIT_TABLE
   Key: AUD_IDEN_CD

   Keep one row per ID
   Process existing #BATCH_IDS
   Commit on success / rollback on failure
   ============================================== */

declare @ID int
declare @CNT int
declare @TO_DELETE int
declare @AFTER int
declare @SQL varchar(1000)
declare @DELETED int
declare @ACTUAL_DELETED int
declare @DELETE_ERROR int
declare @ERROR_COUNT int
declare @PROCESSED int
declare @EXPECTED_IDS int
declare @START_TIME datetime

/* Initialize */

select @DELETED = 0,
       @ERROR_COUNT = 0,
       @PROCESSED = 0,
       @START_TIME = getdate()

/* Safety checks before starting */

if @@trancount != 0
begin
    print 'ABORTED: An existing transaction is open'
    return
end

select @EXPECTED_IDS = count(*)
from #BATCH_IDS

if @EXPECTED_IDS != 100
begin
    print 'ABORTED: #BATCH_IDS must contain exactly 100 IDs'
    return
end

/* Begin purge */

begin transaction

select @ID = min(AUD_IDEN_CD)
from #BATCH_IDS

while @ID is not null
begin

    /* Count rows before deletion */

    select @CNT = count(*)
    from ASHS_AUDIT_TABLE
    where AUD_IDEN_CD = @ID

    if @CNT < 1
    begin
        select @ERROR_COUNT = @ERROR_COUNT + 1
        break
    end

    select @TO_DELETE = @CNT - 1

    if @TO_DELETE > 0
    begin

        /* Dynamic SQL: DELETE TOP N */

        select @SQL =
            'delete top ' +
            convert(varchar(20), @TO_DELETE) +
            ' from ASHS_AUDIT_TABLE where AUD_IDEN_CD = ' +
            convert(varchar(20), @ID)

        exec(@SQL)

        select @DELETE_ERROR = @@error

        if @DELETE_ERROR != 0
        begin
            select @ERROR_COUNT = @ERROR_COUNT + 1
            break
        end

    end

    /* Verify remaining rows */

    select @AFTER = count(*)
    from ASHS_AUDIT_TABLE
    where AUD_IDEN_CD = @ID

    if @AFTER != 1
    begin
        select @ERROR_COUNT = @ERROR_COUNT + 1
        break
    end

    /* Update counters */

    select @DELETED = @DELETED + @TO_DELETE
    select @PROCESSED = @PROCESSED + 1

    /* Progress reporting */

    if @PROCESSED % 10 = 0
    begin
        print 'Processed IDs: %1!', @PROCESSED
        print 'Elapsed seconds: %1!',
              datediff(second, @START_TIME, getdate())
    end

    /* Next ID */

    select @ID = min(AUD_IDEN_CD)
    from #BATCH_IDS
    where AUD_IDEN_CD > @ID

end

/* Final transaction decision */

if @ERROR_COUNT = 0 and @PROCESSED = @EXPECTED_IDS
begin
    commit transaction
    print 'SUCCESS: Batch committed'
end
else
begin
    rollback transaction
    print 'FAILED: Batch rolled back'
end

/* Final report */

select
    @EXPECTED_IDS as EXPECTED_IDS,
    @PROCESSED as PROCESSED_IDS,
    @DELETED as TOTAL_DELETED,
    @ERROR_COUNT as ERROR_COUNT,
    datediff(second, @START_TIME, getdate()) as ELAPSED_SECONDS

select @@trancount as OPEN_TRANSACTIONS
