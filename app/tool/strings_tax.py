# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary

# Tax and receipt strings: owner console (VAT, withholding, tax invoices), partner earnings and the
# customer checkout receipt options. Columns: ko (source), en.
# i18n-archive: extra languages archived in archive/i18n-extra-languages (see README to restore)
S = {
  "tTaxSection": ["세무", "Tax"],
  "tVatQuarter": ["{q}분기 부가세 CSV", "Q{q} VAT CSV"],
  "tVatYear": ["연도", "Year"],
  "tExportWithholding": ["지급명세서 CSV", "Withholding statement CSV"],
  "tExportTaxInvoices": ["세금계산서 업로드 CSV", "Tax invoice upload CSV"],
  "tReExport": ["다시 내보내기", "Export again"],
  "tReExportTitle": ["다시 내보내기", "Export again"],
  "tReExportConfirm": ["이미 내보낸 세금계산서 요청을 같은 파일로 다시 받아요. 파일을 잃어버렸거나 손상됐을 때만 사용하세요.", "Downloads the already exported tax invoice requests again. Use only if the file was lost or damaged."],
  "tTaxLayoutNote": ["홈택스 실제 양식과 대조한 뒤 올려주세요. 열 구성은 아직 확인되지 않았어요.", "Check the columns against the 홈택스 template before uploading. Layout not yet verified."],
  "tCashPending": ["대기", "Pending"],
  "tTaxInvoices": ["세금계산서", "Tax invoices"],
  "tApprovalNumber": ["승인번호", "Approval no."],
  "tIssuedOn": ["발행일", "Issued on"],
  "tMarkIssued": ["발행 완료 표시", "Mark as issued"],
  "tQueueEmpty": ["대기 중인 요청이 없어요", "No requests waiting"],
  "tWithholdingLabel": ["원천징수", "Withholding"],
  "tGrossAmount": ["지급총액", "Gross"],
  "tIncomeTax": ["소득세", "Income tax"],
  "tLocalTax": ["지방소득세", "Local income tax"],
  "tNetAmount": ["실지급액", "Net"],
  "tNoWithholding": ["원천징수 없음 (사업자 등록)", "No withholding (registered business)"],
  "tEstWithholding": ["예상 원천징수 (미지급분 기준)", "Estimated withholding (pending)"],
}

# Partner tax-type control (owner console payout card).
S.update({
  "tTaxType": ["세무 유형", "Tax type"],
  "tTaxFreelancer": ["프리랜서 (원천징수)", "Freelancer (withheld)"],
  "tTaxBusiness": ["사업자 등록 (원천징수 없음)", "Registered business (no withholding)"],
})

# Receipt settings line in the payment picker (customer app).
