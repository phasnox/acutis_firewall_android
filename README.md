# Acutis Firewall

<p align="center">
  <img src="assets/acutis_logo.png" alt="Acutis Firewall Logo" width="200"/>
</p>

<p align="center">
  <a href="https://github.com/phasnox/acutis_firewall_android/actions/workflows/android-ci.yml">
    <img src="https://github.com/phasnox/acutis_firewall_android/actions/workflows/android-ci.yml/badge.svg" alt="Build Status"/>
  </a>
  <img src="https://img.shields.io/badge/Android-10%2B-brightgreen" alt="Android 10+"/>
  <img src="https://img.shields.io/badge/Kotlin-1.9-purple" alt="Kotlin"/>
  <img src="https://img.shields.io/badge/License-MIT-blue" alt="License"/>
  <a href="https://acutis.castillo.sh/donate">
    <img src="https://img.shields.io/badge/Bitcoin-donate-F7931A?logo=bitcoin&amp;logoColor=white" alt="Donate Bitcoin"/>
  </a>
</p>

Acutis Firewall is a free, open-source parental control app for Android. It blocks adult content, malware and gambling on the device itself with a local DNS firewall, sets daily time limits, and keeps a child from removing it — no account, no subscription, no ads and no analytics (MIT licence).

**Download:** [Google Play](https://play.google.com/store/apps/details?id=com.acutis.firewall) · [F-Droid](https://f-droid.org/packages/com.acutis.firewall/) · [APK release](https://github.com/phasnox/acutis_firewall_android/releases/latest) · [acutis.castillo.sh](https://acutis.castillo.sh)

## Guides

Every guide is on the site, [acutis.castillo.sh/help](https://acutis.castillo.sh/help). In Spanish: [acutis.castillo.sh/es/ayuda](https://acutis.castillo.sh/es/ayuda).

- [How to block adult content on Android](https://acutis.castillo.sh/block-adult-content-android.html) — three methods, what each one misses, five-minute setup.
- [How to block YouTube on Android](https://acutis.castillo.sh/block-youtube-android.html) — the app and youtube.com, or only at set times.
- [DNS filtering for parental control on Android](https://acutis.castillo.sh/dns-filtering-android.html) — why it covers most apps, and how it differs from a filtering resolver.
- [A free Google Family Link alternative for Android](https://acutis.castillo.sh/family-link-alternative.html) — what Family Link does well and where an on-device filter fits.
- [Uninstall protection](https://acutis.castillo.sh/uninstall-protection.html) — what Android really allows, and what a determined child can still do.
- [Forgot your PIN?](https://acutis.castillo.sh/forgot-pin.html) — how to get back in on each setup.

## Features

### Content Blocking
- **VPN-based DNS filtering** - Intercepts DNS queries locally to block dangerous domains
- **No external server required** - All filtering happens on-device for privacy
- **Works across apps that use the phone's DNS** - Not limited to browsers. Queries to the phone's resolver and well-known public resolvers are filtered, including their encrypted DNS hostnames; apps with a custom encrypted resolver or a hardcoded IP can bypass it
- **Per-app VPN exclusions** - Apps that break behind any VPN (wireless Android Auto, Google Home) bypass the tunnel automatically; Settings has a PIN-gated picker to add more. Excluded apps are not filtered

### Pre-built Blocklists
- **Adult content** - Blocks pornographic and explicit material
- **Malware/Phishing** - Protects against known malicious domains (sources: URLhaus, StevenBlack/hosts and the [NetAPI compromised domains list](https://netapi.com/compromised-urls/), CC BY 4.0)
- **Gambling** - Optional blocking of gambling sites
- **Social Media** - Optional blocking of social media platforms

### Custom Blocklists
- Create custom lists for specific blocking needs
- Add/remove individual domains
- Enable/disable lists independently
- Wildcard support (`*.example.com`)

### Time-Based Rules
- **Daily limits** - Set maximum usage time per day (e.g., 1 hour of YouTube)
- **Scheduled blocking** - Block content during specific hours (e.g., bedtime)
- **Day-of-week selection** - Apply rules only on certain days
- **Target selection** - Apply rules to domains, categories, or custom lists

### PIN Protection
- Secure settings with a 4-digit PIN
- PIN required to disable blocking or modify settings
- Enabling protections does not require PIN (only disabling)
- PIN also gates the notification's "Disable Firewall" action and time-rule changes
- Forgot it? See [Forgot your PIN?](https://acutis.castillo.sh/forgot-pin)

### Uninstall Protection
- Optional device-administrator registration blocks uninstall at the OS level
- Removing protection in-app requires the parent PIN; you are alerted if the device admin is deactivated from system Settings, even if app storage is cleared afterwards
- Force stop and Clear storage are greyed out while it is on; clearing storage over adb is detected
- Optional Device Owner setup for genuinely unremovable protection
- See the [uninstall protection guide](https://acutis.castillo.sh/uninstall-protection); all guides are at [acutis.castillo.sh/help](https://acutis.castillo.sh/help)

## Screenshots

<p align="center">
  <img src="assets/main.jpg" width="200" alt="Main Screen"/>
  <img src="assets/blocked_screen.jpg" width="200" alt="Blocked Sites"/>
  <img src="assets/time_rules.jpg" width="200" alt="Time Rules"/>
  <img src="assets/settings.jpg" width="200" alt="Settings"/>
</p>

| Main Screen | Blocked Sites | Time Rules | Settings |
|:-----------:|:-------------:|:----------:|:--------:|
| Toggle protection on/off | Manage blocklist categories | Create time-based rules | Configure app settings |

## Technical Details

### Architecture
- **Language**: Kotlin
- **Min SDK**: 29 (Android 10)
- **Target SDK**: 36 (Android 16)
- **UI**: Jetpack Compose with Material 3
- **Database**: Room for blocklists and time rules
- **Preferences**: Encrypted DataStore for PIN storage
- **DI**: Hilt for dependency injection
- **Background**: Foreground Service for VPN

### How It Works

1. The app creates a local VPN tunnel using Android's `VpnService`
2. All DNS queries are routed through the VPN
3. Queries for blocked domains return NXDOMAIN (domain not found)
4. Allowed queries are forwarded to upstream DNS: the active network's DNS server captured before the VPN starts, falling back to Cloudflare (1.1.1.1). Settings > Network > DNS server can override it with a fixed IPv4 or IPv6 address; leaving the field blank restores the automatic server
5. Time rules are evaluated in real-time for dynamic blocking

## Building

### Prerequisites
- Android Studio Hedgehog or newer
- JDK 17
- Android SDK 35

### Build Steps

```bash
# Clone the repository
git clone https://github.com/phasnox/acutis_firewall_android.git
cd acutis_firewall_android

# Build debug APK
./gradlew assembleDebug

# Run unit tests
./gradlew testDebugUnitTest

# Run lint checks
./gradlew lintDebug
```


## Testing

```bash
# Run all unit tests
./gradlew testDebugUnitTest

# Run specific test class
./gradlew testDebugUnitTest --tests "com.acutis.firewall.viewmodel.HomeViewModelTest"
```

## Permissions

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
```

## Privacy

- **No data collection** - All filtering happens locally on your device
- **No external servers** - DNS queries go directly to your network's DNS server, or to the custom resolver you configure, and never through us
- **No analytics** - The app does not track usage or behavior
- **Encrypted PIN** - PIN is stored using Android's EncryptedSharedPreferences

## Support the project

Acutis Firewall is free, has no ads, no accounts and no analytics. Donations pay for
test devices, blocklist hosting and the time spent keeping the app working on new
Android releases. Every contribution is optional; the app stays complete without one.

<p align="center">
  <img src="docs/images/bitcoin-donate-qr.png" width="180" alt="Bitcoin donation QR code"/>
</p>

**Bitcoin (mainnet):** `bc1q408lpl7etcfwdvuxh84wvcwc6gvzwdktu2quce`

- Scan the QR code with a phone wallet such as BlueWallet, or paste the address into a
  desktop wallet such as Electrum, Sparrow, Muun or Bitcoin Core.
- Send any amount. No account, email or name is needed.
- Confirm the address starts with `bc1q` and ends with `tu2quce` before sending.
- Check a donation arrived on
  [mempool.space](https://mempool.space/address/bc1q408lpl7etcfwdvuxh84wvcwc6gvzwdktu2quce).

Step-by-step instructions, including fee and safety notes:
[acutis.castillo.sh/donate](https://acutis.castillo.sh/donate).

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.
