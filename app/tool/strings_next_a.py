# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary

# Next wave, package A: payment gateway disconnect guard. Columns: ko (source), en.
S = {
  "err_gateway_has_refundable_payments": ["이 결제사로 받은 결제 중 아직 환불할 수 있는 결제(결제 후 1년 이내)가 있어 연결을 끊을 수 없어요. 연결을 끊으면 그 환불이 실패해요. 새 결제만 멈추려면 토스페이먼츠의 사용을 끄세요.", "Payments taken through this gateway can still be refunded (up to a year after payment), so it can't be disconnected: those refunds would fail. To stop new payments only, turn Toss Payments' Active off."],
  "err_gateway_account_changed": ["이 결제사로 받은 결제, 저장된 카드나 남은 환불이 아직 지금 계정(토스페이먼츠 MID)에 있어서 다른 계정으로 바꿀 수 없어요. 바꾸면 그 조회와 환불이 새 계정으로 가서 실패해요. 같은 계정에서 새로 받은 키로 바꾸는 건 돼요.", "Payments, saved cards or refunds on this gateway still belong to the current account (Toss Payments MID), so it can't switch to another account: their lookups and refunds would go to the new one and fail. A new key from the same account is fine."],
}
