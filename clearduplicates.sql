/* UAT ONLY - ASHS_AUDIT_TABLE overnight cleanup */

declare @ID numeric(10,0)
declare @LAST_ID numeric(10,0)
declare @CNT int
declare @AFTER int
declare @TO_DELETE int
declare @SQL varchar(1000)
declare @ERR int
declare @BATCH_COUNT int
declare @BATCH_DELETED int
declare @TOTAL_PROCESSED int
declare @TOTAL_DELETED int
declare @BATCH_NUMBER int
declare @START_TIME datetime
declare @STOP_TIME datetime
declare @FAILED int

select @START_TIME = getdate(),
       @STOP_TIME = dateadd(hour, 6, getdate()),
       @LAST_ID = null,
       @TOTAL_PROCESSED = 0,
       @TOTAL_DELETED = 0,
       @BATCH_NUMBER = 0,
       @FAILED = 0

if @@trancount != 0
begin
    print 'ABORTED: Existing transaction is open'
    return
end

if object_id('tempdb..#DUP_IDS') is null
begin
    print 'ABORTED: #DUP_IDS is not available in this session'
    return
end

print 'START: Overnight cleanup'

while getdate() < @STOP_TIME and @FAILED = 0
begin
    select @BATCH_COUNT = 0,
           @BATCH_DELETED = 0

    begin transaction

    while @BATCH_COUNT < 10 and @FAILED = 0
    begin
        select @ID = min(AUD_IDEN_CD)
        from #DUP_IDS
        where @LAST_ID is null
           or AUD_IDEN_CD > @LAST_ID

        if @ID is null
            break

        select @CNT = count(*)
        from ASHS_AUDIT_TABLE
        where AUD_IDEN_CD = @ID

        select @ERR = @@error

        if @ERR != 0 or @CNT < 1
        begin
            select @FAILED = 1
            break
        end

        select @TO_DELETE = @CNT - 1

        if @TO_DELETE > 0
        begin
            select @SQL =
                'delete top ' +
                convert(varchar(20), @TO_DELETE) +
                ' from ASHS_AUDIT_TABLE where AUD_IDEN_CD = ' +
                convert(varchar(20), @ID)

            exec (@SQL)

            select @ERR = @@error

            if @ERR != 0
            begin
                select @FAILED = 1
                break
            end
        end

        select @AFTER = count(*)
        from ASHS_AUDIT_TABLE
        where AUD_IDEN_CD = @ID

        select @ERR = @@error

        if @ERR != 0 or @AFTER != 1
        begin
            select @FAILED = 1
            break
        end

        select @BATCH_DELETED = @BATCH_DELETED + @TO_DELETE,
               @BATCH_COUNT = @BATCH_COUNT + 1,
               @LAST_ID = @ID
    end

    if @FAILED = 1
    begin
        rollback transaction
        print 'FAILED: Current batch rolled back'
        break
    end

    if @BATCH_COUNT = 0
    begin
        rollback transaction
        print 'FINISHED: No more IDs'
        break
    end

    commit transaction

    select @BATCH_NUMBER = @BATCH_NUMBER + 1,
           @TOTAL_PROCESSED = @TOTAL_PROCESSED + @BATCH_COUNT,
           @TOTAL_DELETED = @TOTAL_DELETED + @BATCH_DELETED

    print 'COMMITTED batch %1!, IDs %2!, deleted %3!',
          @BATCH_NUMBER, @BATCH_COUNT, @BATCH_DELETED

    print 'TOTAL: IDs %1!, rows deleted %2!',
          @TOTAL_PROCESSED, @TOTAL_DELETED
end

select
    @START_TIME as START_TIME,
    getdate() as END_TIME,
    @BATCH_NUMBER as COMMITTED_BATCHES,
    @TOTAL_PROCESSED as PROCESSED_IDS,
    @TOTAL_DELETED as TOTAL_DELETED,
    @FAILED as FAILED,
    @@trancount as OPEN_TRANSACTIONS
