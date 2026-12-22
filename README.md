# epup

<img src="artwork/appicon.svg" alt="epup app icon" width="96" height="96">

epup is an Android app that transfers images to compatible e-paper devices over NFC. Crop or resize an image, preview it in the display's limited palette, and save it to the in-app gallery for transfer.

## Requirements

- An Android phone running Android 9 or later with NFC enabled.
- A compatible NFC e-paper device listed below.

| Vendor | Model | Resolution | Colors |
| --- | --- | --- | --- |
| Hipoink | Einky 1.54-inch (4-color) | 200 × 200 | Black, white, red, yellow |
| Hipoink | Einky 1.54-inch (6-color) | 240 × 240 | Black, white, red, yellow, green, blue |

Compatibility also depends on the device's configuration. Look for **Ready to transfer** after scanning it.

## Update your e-paper display

1. Open epup and hold the device against the back of your phone to identify it. Tap **Open gallery** once it has been read.
2. To use your own image, tap **Add photo** and choose one. Use **Resize** to crop, stretch, or fit it with white padding. Use **Reduction** to compare how different dithering methods render the image in the display's colors. When the preview looks right, tap **Save to gallery**.
3. Open the saved image or the included sample in the gallery and tap **Transfer to keychain**. When prompted, hold the device against the phone and keep it in place until epup shows **Display update complete**.

If the device is hard to read, move it slowly across the back of your phone to find the NFC antenna. If it moves out of range during transfer, return to **Image details** and start the transfer again.

The 4-color and 6-color models have separate galleries. To switch models, open the gallery menu and choose **Read another tag**.

## Acknowledgments

epup used these projects as references.

- Four-color keychain image format and transfer behavior from [dithr](https://github.com/redphx/dithr).
- Six-color keychain image format and transfer behavior from [irotag](https://github.com/showyou/irotag).
- Reference palettes for approximating e-paper colors in previews from [OpenDisplay's epaper-dithering](https://github.com/OpenDisplay/epaper-dithering).

## License

epup is released under the [MIT License](LICENSE).
