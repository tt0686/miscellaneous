
/* ==============================================
   COPY SHORT ACCOUNT FOR TESTING
   ============================================== */

DECLARE @newShaId   numeric(18,0)
DECLARE @keyrange   int
DECLARE @errorcode  int
DECLARE @sqlError   int
DECLARE @rows       int

/* 1. Copy original account to temporary table */
SELECT *
INTO #ShortAccCopy
FROM dbo.ASHS_SHORT_ACC
WHERE SHA_IDEN_CD = 948745

/* 2. Generate a new account identifier */
SELECT @keyrange = 1

EXEC dbo.f_get_iden_p
    'ASHS_SHORT_ACC',
    @keyrange,
    @newShaId OUTPUT,
    @errorcode OUTPUT

/* 3. Proceed only if identifier generation succeeds */
IF @errorcode = 0 AND @newShaId IS NOT NULL
BEGIN

    /* 4. Change the three requested columns */
    UPDATE #ShortAccCopy
    SET
        SHA_IDEN_CD = @newShaId,
        SHA_CREA_DT = DATEADD(day,
                            DATEDIFF(day, '19000101', GETDATE()),
                            '19000101'),
        SHA_ST_CD = '0'

    /* 5. Insert copied account */
    BEGIN TRAN

    INSERT INTO dbo.ASHS_SHORT_ACC
    SELECT *
    FROM #ShortAccCopy

    SELECT
        @sqlError = @@error,
        @rows = @@rowcount

    IF @sqlError = 0 AND @rows = 1
    BEGIN
        COMMIT TRAN

        SELECT @newShaId AS NewShortAccountId
    END
    ELSE
    BEGIN
        ROLLBACK TRAN
        PRINT 'Error inserting copied short account'
    END
END
ELSE
BEGIN
    PRINT 'Error generating new identifier'
END

DROP TABLE #ShortAccCopy
