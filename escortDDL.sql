/* AER SHS 163 - Final short account status and audit */

SELECT
    @asStatusNotTreated = '0',
    @asStatusPartially  = '1',
    @asStatusTreated    = '2',
    @asNotValidated     = 'I'


/* 1. Identify the current short account */

SELECT @asShaId = SP_SHA_IDEN_CD
FROM dbo.ASHS_SHORT_POS
WHERE SP_IDEN_CONST_CD = @idenConstCd_num
  AND SP_SHA_IDEN_CD = @shaIdenCd_num

IF @asShaId IS NULL
BEGIN
    RAISERROR 40001
        'Short account not found for current position'
    RETURN 99
END


/* 2. Get the underlying securities account
      and preserve the current account status */

SELECT
    @asSaId = SHA_SA_IDEN_CD,
    @asOldStatus = SHA_ST_CD
FROM dbo.ASHS_SHORT_ACC
WHERE SHA_IDEN_CD = @asShaId

IF @asSaId IS NULL OR @asOldStatus IS NULL
BEGIN
    RAISERROR 40001
        'Invalid current short account'
    RETURN 99
END


/* 3. Count expected positions from cleaned integration data */

SELECT @asExpected = COUNT(*)
FROM dbo.TEMP_ASHS_INTEGRATION fi

INNER JOIN dbo.ASHS_SEC_ACC sa
    ON sa.SA_CD = fi.FI_SA_CD
   AND sa.SA_BK_CD = fi.FI_SA_BK_CD
   AND sa.SA_BCH_CD = fi.FI_SA_BCH_CD

WHERE sa.SA_IDEN_CD = @asSaId

/* IMPORTANT:
   Restrict fi to the current import batch here
   if several batches can coexist in this table.
*/


/* 4. Count positions created for the current account */

SELECT @asTotal = COUNT(*)
FROM dbo.ASHS_SHORT_POS p
WHERE p.SP_SHA_IDEN_CD = @asShaId


/* 5. Finalize only when every expected position exists */

IF @asExpected > 0 AND @asTotal = @asExpected
BEGIN

    /* Count treated positions */

    SELECT @asTreated = ISNULL(SUM(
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

    SELECT @asReassigned = COUNT(*)
    FROM dbo.ASHS_SHORT_POS p

    INNER JOIN dbo.ASHS_SHORT_ACC a
        ON a.SHA_IDEN_CD = p.SP_SHA_IDEN_CD

    INNER JOIN dbo.ASHS_SEC_ACC sa
        ON sa.SA_IDEN_CD = a.SHA_SA_IDEN_CD

    WHERE p.SP_SHA_IDEN_CD = @asShaId

      AND (
          p.SP_REASON_CD IS NULL
          OR LTRIM(RTRIM(p.SP_REASON_CD))
             IN ('', '0', '000')
      )

      AND p.REAFFECT_SECTOR IS NOT NULL

      AND LTRIM(RTRIM(p.REAFFECT_SECTOR)) <> ''

      AND sa.SA_SECTOR_CD IS NOT NULL

      AND UPPER(LTRIM(RTRIM(p.REAFFECT_SECTOR)))
          <> UPPER(LTRIM(RTRIM(sa.SA_SECTOR_CD)))

      AND p.SP_VAL_STATUS = @asNotValidated


    /* 6. Determine the final account status */

    IF @asTreated = @asTotal
        SELECT @asNewStatus = @asStatusTreated

    ELSE IF @asTreated = 0 AND @asReassigned = 0
        SELECT @asNewStatus = @asStatusNotTreated

    ELSE
        SELECT @asNewStatus = @asStatusPartially


    /* 7. Update only if the status has changed */

    IF @asOldStatus <> @asNewStatus
    BEGIN

        UPDATE dbo.ASHS_SHORT_ACC
        SET SHA_ST_CD = @asNewStatus
        WHERE SHA_IDEN_CD = @asShaId
          AND SHA_ST_CD = @asOldStatus

        SELECT
            @asSqlError = @@error,
            @asRowsUpdated = @@rowcount

        IF @asSqlError <> 0 OR @asRowsUpdated <> 1
        BEGIN
            RAISERROR 40001
                'Error updating short account status'
            RETURN 99
        END


        /* 8. Prepare the audit values */

        SELECT @asAuditOld =
            CASE @asOldStatus
                WHEN '0' THEN 'Not Treated'
                WHEN '1' THEN 'Partially Treated'
                WHEN '2' THEN 'Treated'
                ELSE @asOldStatus
            END

        SELECT @asAuditNew =
            CASE @asNewStatus
                WHEN '0' THEN 'Not Treated'
                WHEN '1' THEN 'Partially Treated'
                WHEN '2' THEN 'Treated'
                ELSE @asNewStatus
            END


        /* 9. INSERT ACCOUNT AUDIT HERE

           Account ID = @asShaId
           Element    = Short Account
           Action     = Update
           Field      = Status Code
           Old Value  = @asAuditOld
           New Value  = @asAuditNew

           Use the existing SHS audit procedure.

           Its exact parameter signature still needs
           to be verified.
        */

    END

END
/* If counts do not match, leave the account unchanged. */
