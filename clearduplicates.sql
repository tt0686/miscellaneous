declare @batch int
declare @deleted int
declare @err int
declare @total int
declare @start datetime
declare @elapsed int
declare @failed int

select @batch = 1,
       @total = 0,
       @failed = 0

while @batch <= 10 and @failed = 0
begin
    select @start = getdate()

    begin transaction

    delete top 10000
    from dbo.ASHS_AUDIT_TABLE
    where AUD_UPDT_DT >= '20110101'
      and AUD_UPDT_DT < '20120101'

    select @deleted = @@rowcount,
           @err = @@error

    if @err != 0
    begin
        rollback transaction
        select @failed = 1
        print 'ERROR: Batch rolled back'
        break
    end

    commit transaction

    select @elapsed = datediff(ss, @start, getdate()),
           @total = @total + @deleted

    print 'Batch %1!: deleted %2! rows in %3! seconds',
          @batch, @deleted, @elapsed

    if @deleted = 0
        break

    select @batch = @batch + 1
end

select
    @total as TOTAL_DELETED,
    @failed as FAILED,
    @@trancount as OPEN_TRANSACTIONS
