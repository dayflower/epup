# E-paper development notes

The app identifies the keychain, opens the matching gallery, and verifies the destination again when the user starts a transfer.

See [AGENTS.md](../AGENTS.md) for Android build and test commands and the code map.

## CI and releases

Pull requests into `main` and pushes to `main` run Gradle checks and build the debug APK. The checks include JVM tests, Android Lint, and any style checks enabled in the build. The workflow run provides the reports and, on success, an installable debug APK.

1. Set `versionName` and increase `versionCode` in [app/build.gradle.kts](../app/build.gradle.kts), then merge the change into `main` and wait for CI to pass.
2. In GitHub Actions, open **Android release**, select **Run workflow**, and choose `main`. After the APK passes signature verification, the workflow tags the commit it built with `v` followed by the APK's `versionName` (for example, `v0.1.5`) and creates a draft release with the signed APK attached.
3. Check the generated release notes and install the signed APK from the draft on an NFC-enabled phone before publishing. When updating an existing release, also check that the APK installs over the previous version.

The release workflow uses the Base64-encoded PKCS #8 DER key in the `ANDROID_SIGNING_KEY_BASE64` Actions secret and the corresponding [public certificate](../.github/signing/epup-cert.pem). Keep a secure backup of both signing files and the local key passphrase for future updates.

## Supported keychains and panels

| NFC keychain | Good Display panel | Resolution | Inks | Public datasheet |
| --- | --- | --- | --- | --- |
| Hipoink Einky 1.54-inch (4-color) | `GDEM0154F61H` | 200 × 200 | Black, white, red, yellow | [GDEM0154F61H specification download](https://www.good-display.com/companyfile/2085.html) |
| Hipoink Einky 1.54-inch (6-color) | `GDEH0154E01` | 240 × 240 | Black, white, red, yellow, green, blue | [GDEH0154E01 specification download](https://www.good-display.com/companyfile/2038.html) |

The panel datasheets describe the display modules. The app communicates with the keychain controller via Android `IsoDep`. For configuration, image upload, and refresh commands, see the [NFC FMSC ESL User Development Manual](https://www.good-display.com/companyfile/1835.html) and the [FMSC NFC Protocol download](https://www.good-display.com/companyfile/2066.html). For keychain-specific encoding and orientation, see [dithr](https://github.com/redphx/dithr) and the [irotag protocol guide](https://github.com/showyou/irotag/blob/main/protocol.md).

## Transfer behavior to preserve

- Keep logical inks, preview RGB values, and NFC pixel codes distinct. `Transfer` reads the destination configuration again immediately before sending image data and rebuilds the payload if the destination uses different compatible pixel codes. The four-color layout uses 2-bit pixels and one destination. The six-color layout uses 4-bit pixels and four destinations, with pixel codes taken from the low nibble of each entry in a valid `E0` palette when present.
- A tested four-color keychain reports an `A0` value that looks like a two-color configuration. Identification uses `C0`, `A0`, and `D1` together. The four-color upload gate currently requires the tested `A0` and `D1` values and an absent `E0`. Verify any additional configuration on hardware before expanding upload eligibility.
- Both compression settings use `D3` with LZO1X. **Always use literal-only LZO1X** still sends LZO1X blocks, and **Compress when smaller** compares the total sizes of the resulting APDUs. A full-size fragment produces a 257-byte APDU. The app checks the phone's transceive limit against the largest command in the prepared upload. Raw `D2` uploads remain unverified.
- Each `D3` fragment and the `D4` refresh request must receive exactly `90 00`. Starting three seconds after `D4` is acknowledged, the app polls `DE` every 750 ms plus exchange time while the device reports busy (`01 90 00`). The app confirms completion on idle (`00 90 00`). The refresh deadline is 90 seconds after the `D4` acknowledgment, within the 150-second overall transfer deadline.

## Hardware verification

Run the [JVM tests](../app/src/test/java/com/github/dayflower/epup) for changes to image preparation, gallery behavior, configuration parsing, byte packing, or transfer state handling. For changes that affect the bytes on the wire or NFC timing, also run a gallery upload on an NFC-enabled phone with each affected keychain.

1. Prepare a test image with a border, distinct marks in different corners, and separate patches for every supported ink. Save it to the gallery and compare the physical result with the preview after uploading. Change a visible detail between runs so a retained image cannot pass as a fresh update.
2. Keep the app in the foreground and hold the keychain in a fixed position against the phone through **Display update complete**. If contact is lost, inspect the physical display and start a fresh attempt from **Image details** if needed. A lost connection after the `D4` acknowledgment leaves the refresh outcome unconfirmed.
3. On a debug build, capture `adb logcat -s EpupTransfer:I` during the run. The log includes selected configuration fields, `D3` fragment headers, NFC replies, and elapsed times. Image payload bytes are omitted. Record the phone, app version, keychain profile, time from `D4` acknowledgment to idle, and visible result.

### Observations on actual devices

- **Four-color.** Both the compressor and literal-only LZO1X produced the expected orientation and color placement with the tested fallback palette. Idle arrived about 71 seconds after `D4` in one run and about 29 seconds in another. A separate gallery upload took about 35 seconds. Use the status reply to detect completion and allow for that variation when changing refresh timing.
- **Six-color.** One attempt received acknowledgments for every image fragment and for `D4`, then Android invalidated the tag handle before the first `DE` response. A retry with a five-second Android reader-mode presence-check delay and the keychain held fixed reached idle about 30 seconds after `D4`. The app applies that delay to six-color uploads. Preserve the first-poll timing relative to the presence check when changing reader mode and retest on hardware.
