// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Conversion and retention rules: welcome offer, referral rewards, honest social-proof numbers.
//! Pure functions; the API decides the facts (booking counts, payment state) and passes them in.

use crate::{DomainError, Won, pricing::PriceBreakdown};
use serde::{Deserialize, Serialize};

/// Social-proof counts stay hidden below this, so a tiny number never persuades.
pub const MIN_PROOF_COUNT: i64 = 10;
/// Seats are shown as scarce only when this many or fewer remain.
pub const SCARCE_SEATS: u32 = 2;
const MAX_PERCENT: i64 = 50;
const MAX_AMOUNT: i64 = 100_000;
const PERCENT_BASE: i64 = 100;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DiscountKind {
    Amount,
    Percent,
}

/// Owner-configured first-booking discount. Off by default.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct WelcomeOffer {
    pub enabled: bool,
    pub kind: DiscountKind,
    pub value: i64,
}

impl Default for WelcomeOffer {
    fn default() -> Self {
        Self {
            enabled: false,
            kind: DiscountKind::Amount,
            value: 5_000,
        }
    }
}

impl WelcomeOffer {
    pub fn validate(&self) -> Result<(), DomainError> {
        let (min, max) = match self.kind {
            DiscountKind::Amount => (1, MAX_AMOUNT),
            DiscountKind::Percent => (1, MAX_PERCENT),
        };
        if (min..=max).contains(&self.value) {
            Ok(())
        } else {
            Err(DomainError::OutOfRange("welcome_value"))
        }
    }

    /// Discount for a list price, never more than the price itself.
    pub fn discount_for(&self, list: Won) -> Won {
        if !self.enabled {
            return Won::ZERO;
        }
        match self.kind {
            DiscountKind::Amount => Won(self.value).min(list),
            DiscountKind::Percent => Won(list.0 * self.value / PERCENT_BASE).round100().min(list),
        }
    }
}

/// The welcome offer applies to the customer's first booking of any status (a cancelled
/// first booking still counts, so cancel-and-rebook can't repeat it) and never on top of a coupon.
pub fn welcome_applies(offer: &WelcomeOffer, prior_bookings: i64, has_coupon: bool) -> bool {
    offer.enabled && prior_bookings == 0 && !has_coupon
}

/// Applies the welcome discount to a server-computed price (the list price stays untouched).
pub fn apply_welcome(price: PriceBreakdown, offer: &WelcomeOffer) -> PriceBreakdown {
    let after_multi = price.list_price.saturating_sub(price.multi_discount);
    let discount = offer.discount_for(after_multi);
    PriceBreakdown {
        discount,
        total: after_multi.saturating_sub(discount),
        ..price
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct ReferralOffer {
    pub enabled: bool,
    /// Won given to both the friend and the referrer.
    pub amount: i64,
}

impl Default for ReferralOffer {
    fn default() -> Self {
        Self { enabled: false, amount: 5_000 }
    }
}

impl ReferralOffer {
    pub fn validate(&self) -> Result<(), DomainError> {
        if (1..=MAX_AMOUNT).contains(&self.amount) {
            Ok(())
        } else {
            Err(DomainError::OutOfRange("referral_amount"))
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReferralError {
    SelfReferral,
    AlreadyBooked,
    AlreadyRewarded,
    NotPaid,
}

impl ReferralError {
    pub fn code(self) -> &'static str {
        match self {
            Self::SelfReferral => "self_referral",
            Self::AlreadyBooked => "referee_already_booked",
            Self::AlreadyRewarded => "already_rewarded",
            Self::NotPaid => "not_paid",
        }
    }
}

/// A friend may claim a code only with their own phone and before any booking exists.
pub fn check_claim(referrer_phone: &str, friend_phone: &str, friend_bookings: i64) -> Result<(), ReferralError> {
    if referrer_phone == friend_phone {
        return Err(ReferralError::SelfReferral);
    }
    if friend_bookings > 0 {
        return Err(ReferralError::AlreadyBooked);
    }
    Ok(())
}

/// Rewards fire once, when a friend's booking is completed and paid in full.
pub fn check_reward(already_rewarded: bool, paid_in_full: bool) -> Result<(), ReferralError> {
    if already_rewarded {
        return Err(ReferralError::AlreadyRewarded);
    }
    if !paid_in_full {
        return Err(ReferralError::NotPaid);
    }
    Ok(())
}

/// Paid in full: some money came in, and a quoted job's final price is covered.
pub fn paid_in_full(paid: i64, final_price: Option<i64>) -> bool {
    // No known price means we cannot tell it was paid in full: no reward.
    final_price.is_some_and(|p| paid > 0 && paid >= p)
}

/// What a booking owes: the quoted final price, else the list price, less every discount taken (a fixed booking's
/// coupon and offers, or the coupon chosen when a payment request is paid).
pub fn owed_amount(final_price: Option<i64>, list_price: Option<i64>, discount: i64) -> Option<i64> {
    final_price.or(list_price).map(|price| price - discount)
}

/// Shows a social-proof count only once it is persuasive.
pub fn proof_count(n: i64) -> Option<i64> {
    (n >= MIN_PROOF_COUNT).then_some(n)
}

/// "n자리 남음" is shown only when a slot has a real capacity and 1..=2 seats are left.
pub fn seats_left_to_show(capacity: Option<u32>, used: u32) -> Option<u32> {
    let left = capacity?.saturating_sub(used);
    (1..=SCARCE_SEATS).contains(&left).then_some(left)
}

/// Korean-style masking: 김민수 -> 김*수, 김민 -> 김*, 김 -> 김*. Empty -> generic label.
pub fn mask_name(name: &str) -> String {
    let chars: Vec<char> = name.trim().chars().collect();
    match chars.as_slice() {
        [] => "고객".into(),
        [only] => format!("{only}*"),
        [first, .., last] => {
            let middle = "*".repeat(chars.len() - 2);
            if chars.len() == 2 {
                format!("{first}*")
            } else {
                format!("{first}{middle}{last}")
            }
        }
    }
}

/// Public review text without contact details: runs of 4+ digits (phone numbers, unit numbers, also written
/// with spaces, dots, dashes, slashes or full-width digits) and any word with an `@` and a dot (full-width too)
/// become `***`. Deliberately broad, phones first: a lone 4-digit group may be the end of a phone number, so it
/// is masked. Kept, as no phone has their shape: year-first dates ("2026-11-17"), a year before 년 ("2026년"),
/// a price under 9 digits before 원 ("60000원"; "60000 원" with a space is masked) and booking numbers.
pub fn redact_contacts(text: &str) -> String {
    let no_emails = crate::redact::mask_words(text, "***", |w| w.contains('@') && w.contains('.'));
    crate::redact::mask_digit_runs(&no_emails, 4, "***", false)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn price(list: i64) -> PriceBreakdown {
        PriceBreakdown {
            list_price: Won(list),
            multi_discount: Won::ZERO,
            discount: Won::ZERO,
            total: Won(list),
            minutes: 60,
        }
    }

    #[test]
    fn welcome_is_first_booking_only_and_never_stacks_on_coupons() {
        let on = WelcomeOffer {
            enabled: true,
            kind: DiscountKind::Amount,
            value: 5_000,
        };
        assert!(welcome_applies(&on, 0, false));
        assert!(!welcome_applies(&on, 1, false), "second booking");
        assert!(!welcome_applies(&on, 0, true), "coupon wins, no stacking");
        assert!(!welcome_applies(&WelcomeOffer { enabled: false, ..on }, 0, false), "switched off");
    }

    #[test]
    fn welcome_discount_is_capped_and_rounded_server_side() {
        let amount = WelcomeOffer {
            enabled: true,
            kind: DiscountKind::Amount,
            value: 10_000,
        };
        assert_eq!(amount.discount_for(Won(7_000)), Won(7_000), "never below zero");
        let pct = WelcomeOffer {
            enabled: true,
            kind: DiscountKind::Percent,
            value: 10,
        };
        assert_eq!(pct.discount_for(Won(52_000)), Won(5_200).round100());
        assert_eq!(WelcomeOffer { enabled: false, ..pct }.discount_for(Won(52_000)), Won::ZERO);
        let p = apply_welcome(price(52_000), &amount);
        assert_eq!((p.discount, p.total), (Won(10_000), Won(42_000)));
    }

    #[test]
    fn welcome_config_bounds() {
        assert!(
            WelcomeOffer {
                enabled: true,
                kind: DiscountKind::Percent,
                value: 51
            }
            .validate()
            .is_err()
        );
        assert!(
            WelcomeOffer {
                enabled: true,
                kind: DiscountKind::Percent,
                value: 50
            }
            .validate()
            .is_ok()
        );
        assert!(
            WelcomeOffer {
                enabled: true,
                kind: DiscountKind::Amount,
                value: 0
            }
            .validate()
            .is_err()
        );
        assert!(
            ReferralOffer {
                enabled: true,
                amount: 100_001
            }
            .validate()
            .is_err()
        );
    }

    #[test]
    fn referral_claim_rules() {
        assert_eq!(check_claim("01011112222", "01011112222", 0), Err(ReferralError::SelfReferral));
        assert_eq!(check_claim("01011112222", "01033334444", 1), Err(ReferralError::AlreadyBooked));
        assert_eq!(check_claim("01011112222", "01033334444", 0), Ok(()));
    }

    #[test]
    fn referral_reward_once_and_only_when_paid() {
        assert_eq!(check_reward(false, false), Err(ReferralError::NotPaid));
        assert_eq!(check_reward(true, true), Err(ReferralError::AlreadyRewarded));
        assert_eq!(check_reward(false, true), Ok(()));
        assert!(paid_in_full(47_000, Some(47_000)), "fixed service paid up front");
        assert!(!paid_in_full(47_000, None), "unknown price never counts as paid in full");
        assert!(!paid_in_full(0, None), "nothing paid");
        assert!(!paid_in_full(10_000, Some(50_000)), "quote deposit only");
        assert!(paid_in_full(50_000, Some(50_000)), "quote fully paid");
    }

    #[test]
    fn owed_is_the_price_after_discounts() {
        assert_eq!(owed_amount(None, Some(52_000), 15_000), Some(37_000), "fixed price after coupon");
        assert_eq!(owed_amount(Some(40_000), Some(52_000), 0), Some(40_000), "quoted price wins");
        assert_eq!(owed_amount(Some(45_000), None, 5_000), Some(40_000), "payment request less its coupon");
        assert!(paid_in_full(40_000, owed_amount(Some(45_000), None, 5_000)), "coupon share is not owed");
        assert_eq!(owed_amount(None, None, 0), None, "no price known");
        assert!(
            paid_in_full(37_000, owed_amount(None, Some(52_000), 15_000)),
            "paid what it cost after discount"
        );
    }

    #[test]
    fn social_proof_is_hidden_when_small() {
        assert_eq!(proof_count(9), None);
        assert_eq!(proof_count(10), Some(10));
    }

    #[test]
    fn scarcity_only_when_truly_low() {
        assert_eq!(seats_left_to_show(Some(4), 2), Some(2));
        assert_eq!(seats_left_to_show(Some(4), 3), Some(1));
        assert_eq!(seats_left_to_show(Some(4), 0), None, "plenty left");
        assert_eq!(seats_left_to_show(Some(4), 4), None, "full: handled as SlotFull, not scarcity");
        assert_eq!(seats_left_to_show(None, 99), None, "unlimited slot");
    }

    #[test]
    fn names_are_masked() {
        assert_eq!(mask_name("김민수"), "김*수");
        assert_eq!(mask_name("김민"), "김*");
        assert_eq!(mask_name("김"), "김*");
        assert_eq!(mask_name("  "), "고객");
        assert_eq!(mask_name("Anna Lee"), "A******e");
    }

    /// Each case is (review text, public text). Kept cases have input == output.
    fn check_review(cases: &[(&str, &str)]) {
        for (input, want) in cases {
            assert_eq!(redact_contacts(input), *want, "{input:?}");
        }
    }

    #[test]
    fn public_reviews_hide_phone_numbers() {
        check_review(&[
            ("친절해요 010-1234-5678 연락주세요", "친절해요 *** 연락주세요"),
            ("연락처 010 12 34 56 78", "연락처 ***"),
            ("010 1234 5678", "***"),
            ("연락처 ０１０-１２３４-５６７８ 주세요", "연락처 *** 주세요"),
            ("(010) 1234-5678로 연락", "(***로 연락"),
            ("010/1234/5678", "***"),
            ("010 - 1234 - 5678", "***"),
            ("010\u{2013}1234\u{2013}5678", "***"),
            ("010\u{2212}1234\u{2212}5678", "***"),
            ("010\u{b7}1234\u{b7}5678", "***"),
            ("010\u{a0}1234\u{a0}5678", "***"),
            ("010  1234 5678", "***"),
            ("+82 10 1234 5678", "+***"),
            ("01012345678원", "***원"),
            ("010-1234-5678원", "***원"),
            ("1012345678원", "***원"),
            ("010 2026-11-17", "***"),
        ]);
    }

    #[test]
    fn public_reviews_hide_unit_and_partial_numbers() {
        check_review(&[
            ("101동 1203호", "101동 ***호"),
            ("101동　１２０３호", "101동　***호"),
            ("끝번호 5678", "끝번호 ***"),
            ("1234 5678원", "***원"),
            ("0101년", "***년"),
            ("1203 원룸", "*** 원룸"),
            ("60000 원", "*** 원"),
        ]);
    }

    #[test]
    fn public_reviews_keep_dates_years_prices_and_small_numbers() {
        check_review(&[
            ("3시간 걸렸고 2번 와주셨어요", "3시간 걸렸고 2번 와주셨어요"),
            ("2 3 번 와주셨어요", "2 3 번 와주셨어요"),
            ("2026-11-17에 받았어요", "2026-11-17에 받았어요"),
            ("2026.11.17 방문", "2026.11.17 방문"),
            ("2026년 11월에 이사", "2026년 11월에 이사"),
            ("60000원 냈어요", "60000원 냈어요"),
            ("150,000원", "150,000원"),
            ("예약 BK2611-00012", "예약 BK2611-00012"),
        ]);
    }

    #[test]
    fn public_reviews_hide_emails_including_full_width_signs() {
        check_review(&[
            ("문의 kim@mail.com 으로", "문의 *** 으로"),
            ("문의 kim＠mail.com 으로", "문의 *** 으로"),
            ("문의 kim＠mail．com", "문의 ***"),
            ("좋아요\nkim@mail.com\n감사", "좋아요\n***\n감사"),
        ]);
    }

    #[test]
    fn public_reviews_keep_at_signs_that_are_not_emails() {
        check_review(&[("@김사장님 감사해요", "@김사장님 감사해요"), ("최고＠", "최고＠")]);
    }
}
