UPDATE ASHS_SHORT_POS
SET
    curr.SP_REASON_CD = prev.SP_REASON_CD,
    curr.SP_CDC_COM = prev.SP_CDC_COM,
    curr.SP_USER_ID_POS_SAVE_REASON =
        prev.SP_USER_ID_POS_SAVE_REASON,
    curr.SP_MODI_DT = GETDATE()

FROM ASHS_SHORT_POS curr
INNER JOIN ASHS_SHORT_POS prev
    ON curr.SEC_IDEN_CD = prev.SEC_IDEN_CD
   AND curr.SA_IDEN_CD = prev.SA_IDEN_CD
   AND curr.SP_SHA_IDEN_CD = prev.SP_SHA_IDEN_CD
   AND curr.SP_QTY_MNT = prev.SP_QTY_MNT

WHERE
    -- Current position
    curr.SP_IDEN_CONST_CD = @idenConstCd_num
    AND curr.SP_SHA_IDEN_CD = @shaIdenCd_num

    -- Previous working day
    AND DATEDIFF(dd, prev.SP_CREA_DT, @spCreaDt) =
        CASE
            WHEN DATENAME(dw, @spCreaDt) = 'Monday'
                THEN 3
            ELSE 1
        END

    -- Previous position
    AND prev.SP_SHORT_DUR >= 1

    -- Only copy if both values exist
    AND prev.SP_REASON_CD IS NOT NULL
    AND prev.SP_CDC_COM IS NOT NULL
