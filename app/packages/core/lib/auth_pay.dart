// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

/// Social sign-in, checkout and the payment window.
/// Apps import this next to 'package:core/core.dart'.
library;

export 'src/checkout.dart';
export 'src/checkout_service.dart';
export 'src/pay_brands.dart';
export 'src/pay_i18n.dart';
export 'src/payment_launcher.dart';
export 'src/pay_webview.dart'
    show
        PayRedirectLauncher,
        PayWebViewLauncher,
        appLinkTargets,
        outcomeFromRedirect,
        payAppScheme,
        payPageUri,
        webPayReturnPath;
export 'src/phone_attach.dart';
export 'src/social_auth.dart';
export 'src/social_buttons.dart';
