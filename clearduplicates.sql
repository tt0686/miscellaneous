UPDATE dbo.ASHS_SHORT_POS
SET
    SP_REASON_CD = prev.SP_REASON_CD,
    SP_CDC_COM = prev.SP_CDC_COM,
    SP_USER_ID_POS_SAVE_REASON =
        prev.SP_USER_ID_POS_SAVE_REASON,
    SP_MODI_DT = GETDATE(),

    SP_CLE_CD = (
          dbo.ASHS_SHORT_POS.SP_DE_CD
        + dbo.ASHS_SHORT_POS.SP_NDC_CD
        + dbo.ASHS_SHORT_POS.SP_TU_CD
        + dbo.ASHS_SHORT_POS.SP_DET_CD
        + dbo.ASHS_SHORT_POS.SP_REST_CD
        + dbo.ASHS_SHORT_POS.SP_REAL_FLAG
        + prev.SP_REASON_CD
        + dbo.ASHS_SHORT_POS.SP_CNT_PARTY_CD
    )

FROM dbo.ASHS_SHORT_POS
INNER JOIN dbo.ASHS_SHORT_POS prev
    ON dbo.ASHS_SHORT_POS.SEC_IDEN_CD = prev.SEC_IDEN_CD
   AND dbo.ASHS_SHORT_POS.SA_IDEN_CD = prev.SA_IDEN_CD
   AND dbo.ASHS_SHORT_POS.SP_SHA_IDEN_CD = prev.SP_SHA_IDEN_CD
   AND dbo.ASHS_SHORT_POS.SP_QTY_MNT = prev.SP_QTY_MNT

WHERE
    dbo.ASHS_SHORT_POS.SP_IDEN_CONST_CD = @idenConstCd_num
    AND dbo.ASHS_SHORT_POS.SP_SHA_IDEN_CD = @shaIdenCd_num

    AND DATEDIFF(dd, prev.SP_CREA_DT, @spCreaDt) =
        CASE
            WHEN DATENAME(dw, @spCreaDt) = 'Monday'
                THEN 3
            ELSE 1
        END

    AND prev.SP_SHORT_DUR >= 1
    AND prev.SP_REASON_CD IS NOT NULL
    AND prev.SP_CDC_COM IS NOT NULL
