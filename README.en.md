# SMS Forwarder for Android

An independently maintained, open-source SMS client and multi-channel forwarding gateway based on [Fossify Messages](https://github.com/FossifyOrg/Messages).

[简体中文](README.md) · [Download the latest release](https://github.com/2756826865/android-sms-forwarder/releases/latest) · [Changelog](CHANGELOG.md) · [Report an issue](https://github.com/2756826865/android-sms-forwarder/issues)

## What's new in 1.4.0

Version code: `1405`. [Full release notes and upgrade guide (Chinese)](docs/release-1.4.0.md).

- Forwarding history now shows recorded message sources, matched rules or skip reasons, and individual channel outcomes. An unknown outcome is not a failure: check the destination before retrying.
- Improved pause handling, SMS deduplication, and per-message read marking. Dashboard statistics use the same scope as the detail view and exclude channel tests.
- Fixed settings feedback and theme issues, reduced redundant background activity, and corrected Flyme diagnostics. The battery shortcut opens Android's system estimate; the app does not calculate its own battery percentage.

## Install and update

Download the signed APK from GitHub Releases. If upgrading from the matching signed production app, export and privately store your configuration first, then install over the existing app without uninstalling it. The independently installed `-dev` app is not upgraded by this APK and its configuration does not transfer automatically. Avoid enabling the same forwarding routes in both apps.

Android's normal installer blocks downgrades. Configuration export is not a backup of SMS history or Android permissions. Exports may include channel credentials; keep them private.

## Use the app

- **Classic mode:** SMS conversations and day-to-day messaging.
- **Gateway workbench:** Messages, dashboard, channels, and settings in four areas. Both modes inside the same installation share local data and configuration.
- Set up a forwarding channel, test it, and then configure routing rules. A channel accepting a submission doesn't prove the recipient received it.
- Reception and background behavior vary with Android permissions and vendor settings. See the [configuration and troubleshooting guide (Chinese)](docs/user-guide.md).

## Build and license

See the [build guide](CUSTOM_BUILD.md). Licensed under GPL-3.0. This is not an official Fossify release and is not affiliated with any mobile carrier or messaging service.
