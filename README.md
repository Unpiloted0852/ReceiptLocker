# Receipt Locker

Scan receipts and documents into searchable PDFs, kept only on your phone.

- **No internet access.** The app doesn't request Android's network permission, so it cannot send anything anywhere. No accounts, no cloud, no analytics, no ads.
- **No Google services.** Scanning, page detection and text recognition all run inside the app, using open-source libraries (OpenCV and Tesseract).
- **Not included in Android's cloud backup.** Your documents stay on the device. Use *Back up library* to save a single backup file wherever you choose, and *Restore from backup* to bring it back.

## Features

- **Scan** with the camera, one photo per page, for receipts or long documents. Each page is found, straightened, and cleaned up: shadows and colour casts are removed, and text is sharpened.
- **Review** pages before saving: reorder, rotate, re-crop, delete, or pick a look (Clean, Color, Gray, B&W, Original).
- **Searchable PDFs.** Text is recognised on the device (English and German) and stored invisibly in the PDF, so you can search your whole library and copy text from it.
- **Receipt details filled in for you**: store, date and total are read from the receipt, and you can edit them.
- **Library** grouped by month, with filters for receipts, documents and categories.
- **Add existing photos or PDFs**, or share them to the app from other apps.
- **Share, open or save to Downloads** any document.

## Install

Download the APK from the [latest release](https://github.com/Unpiloted0852/ReceiptLocker/releases/latest) and open it on your phone. Because the app has no internet access, it doesn't check for updates itself. *Menu → Check for updates* shows your version and opens the releases page in your browser.

Moving to a new phone, or from an older build: *Menu → Back up library* on the old one, then *Restore from backup* on the new one.

## Building

Android Studio, or `./gradlew assembleDebug`. Requires JDK 17.

## Support

If the app is useful to you, you can [buy me a coffee on Ko-fi](https://ko-fi.com/unpiloted0852).

## Licenses of included software

- [OpenCV](https://opencv.org/) — Apache License 2.0
- [Tesseract](https://github.com/tesseract-ocr/tesseract) and its [language data](https://github.com/tesseract-ocr/tessdata_fast), via [Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android) — Apache License 2.0
- AndroidX and Jetpack Compose — Apache License 2.0
