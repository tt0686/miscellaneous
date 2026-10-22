
/* =============================================
   RECALCULATE SHORT ACCOUNT STATUS
   ============================================= */

/* Replace with actual SHS database status codes */
SELECT
    @asStatusNotTreated = 'REPLACE_NOT_TREATED',
    @asStatusPartially  = 'REPLACE_PARTIALLY',
    @asStatusTreated    = 'REPLACE_TREATED',
    @asNotValidated     = 'REPLACE_NOT_VALIDATED'

/* Identify the account of the current position */
SELECT @asShaId = SP_SHA_IDEN_CD
FROM dbo.ASHS_SHORT_POS
WHERE SP_IDEN_CONST_CD = @idenConstCd_num

IF @asShaId IS NULL
BEGIN
    RAISERROR 40001
        'Short account not found for current position'
    RETURN 99
END

/* Count all positions and treated positions */
SELECT
    @asTotal = COUNT(*),

    @asTreated = ISNULL(SUM(
        CASE
            WHEN p.SP_REASON_CD IS NOT NULL
             AND LTRIM(RTRIM(p.SP_REASON_CD))
                 NOT IN ('', '0', '000')
            THEN 1
            ELSE 0
        END
    ), 0)

FROM dbo.ASHS_SHORT_POS p
WHERE p.SP_SHA_IDEN_CD = @asShaId


/* Count reassigned positions that are not treated */
SELECT @asReassigned = COUNT(DISTINCT p.SP_IDEN_CONST_CD)
FROM dbo.ASHS_SHORT_POS p
INNER JOIN dbo.ASHS_SEC_ACC sa
    ON p.SP_SA_IDEN_CD = sa.SA_IDEN_CD
WHERE p.SP_SHA_IDEN_CD = @asShaId
  AND (
      p.SP_REASON_CD IS NULL
      OR LTRIM(RTRIM(p.SP_REASON_CD))
         IN ('', '0', '000')
  )
  AND p.REAFFECT_SECTOR IS NOT NULL
  AND LTRIM(RTRIM(p.REAFFECT_SECTOR)) <> ''
  AND sa.SA_SECTOR_CD IS NOT NULL
  AND UPPER(p.REAFFECT_SECTOR) <> UPPER(sa.SA_SECTOR_CD)
  AND p.SP_VAL_STATUS = @asNotValidated


/* Determine the new account status */
IF @asTotal > 0
BEGIN

    IF @asTreated = @asTotal
    BEGIN
        SELECT @asNewStatus = @asStatusTreated
    END
    ELSE IF @asTreated = 0
        AND @asReassigned = 0
    BEGIN
        SELECT @asNewStatus = @asStatusNotTreated
    END
    ELSE
    BEGIN
        SELECT @asNewStatus = @asStatusPartially
    END

    /* Update short account */
    UPDATE dbo.ASHS_SHORT_ACC
    SET SHA_ST_CD = @asNewStatus
    WHERE SHA_IDEN_CD = @asShaId

    SELECT @asSqlError = @@error

    IF @asSqlError <> 0
    BEGIN
        RAISERROR 40001
            'Error updating short account status'
        RETURN 99
    END

END

/* =============================================
   END SHORT ACCOUNT STATUS RECALCULATION
   ============================================= */
