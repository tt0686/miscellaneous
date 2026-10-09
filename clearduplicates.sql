declare @id numeric(10,0)
declare @cnt int
declare @chunk int
declare @sql varchar(500)
declare @err int
declare @processed int
declare @failed int

select @processed = 0,
       @failed = 0

/* List of IDs that currently have duplicates */
select AUD_IDEN_CD
into #DUPS
from dbo.ASHS_AUDIT_TABLE
group by AUD_IDEN_CD
having count(*) > 1


while exists (select 1 from #DUPS)
  and @failed = 0
begin

    /* Get one duplicated ID */
    set rowcount 1

    select @id = AUD_IDEN_CD
    from #DUPS
    order by AUD_IDEN_CD

    set rowcount 0


    /* Check how many rows currently exist for this ID */
    select @cnt = count(*)
    from dbo.ASHS_AUDIT_TABLE
    where AUD_IDEN_CD = @id


    /* Delete everything except ONE row */
    while @cnt > 1
      and @failed = 0
    begin

        if @cnt - 1 > 10000
            select @chunk = 10000
        else
            select @chunk = @cnt - 1


        select @sql =
            'delete top ' +
            convert(varchar(20), @chunk) +
            ' from dbo.ASHS_AUDIT_TABLE ' +
            'where AUD_IDEN_CD = ' +
            convert(varchar(20), @id)


        begin transaction

        exec (@sql)

        select @err = @@error

        if @err != 0
        begin
            rollback transaction
            select @failed = 1
            print 'ERROR - transaction rolled back'
        end
        else
        begin
            commit transaction
        end


        if @failed = 0
        begin
            select @cnt = count(*)
            from dbo.ASHS_AUDIT_TABLE
            where AUD_IDEN_CD = @id
        end

    end


    if @failed = 0
    begin
        delete from #DUPS
        where AUD_IDEN_CD = @id

        select @processed = @processed + 1

        if @processed % 100 = 0
            print 'Processed %1! duplicate IDs', @processed
    end

end


select
    @processed as IDS_PROCESSED,
    @failed as FAILED,
    @@trancount as OPEN_TRANSACTIONS
