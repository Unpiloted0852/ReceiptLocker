# Receipt Locker

Scan receipts and documents into searchable PDFs, kept only on your phone.

- **Your documents never leave your phone.** Nothing is uploaded, synced or shared unless you share it yourself. No accounts, no cloud, no ads.
- **Internet is used for one thing only: checking for updates.** Once a day the app asks GitHub whether a new release exists, and downloads it if you choose to update. It sends nothing about you or your documents, only talks to GitHub, and you can turn the automatic check off in the menu.
- **No usage statistics.** The scanner library's statistics uploader is removed from the app, and text recognition (Tesseract) runs inside the app.
- **Not included in Android's cloud backup.** Use *Back up library* to save a single backup file wherever you choose, and *Restore from backup* to bring it back.

Scanning happens entirely inside the app: a small page-finding model runs on the phone, so the camera picture is never sent anywhere. The system document scanner from Google Play services, which also runs on the device, is available in the menu as an alternative (turn off *Live scanner*).

## Features

- **Live scanner** for receipts and long documents: it outlines the page as you aim, takes it automatically at its sharpest once the phone is steady, skips pages you have already scanned, and crops and straightens each one. Switch to *Manual* to take pages with the shutter.
- **Review** pages before saving: reorder, rotate, delete, pick a look (Clean, Color, Gray, B&W, Original), or adjust the crop by dragging corners with a magnifier.
- **Searchable PDFs.** Text is recognised on the device (English and German) and stored invisibly in the PDF, so you can search your whole library and copy text from it.
- **Receipt details filled in for you**: store, date and total are read from the receipt, and you can edit them.
- **Library** grouped by month, with filters for receipts, documents and categories.
- **Add existing photos or PDFs**, or share them to the app from other apps.
- **Share, open or save to Downloads** any document.

## Install

Download the APK from the [latest release](https://github.com/Unpiloted0852/ReceiptLocker/releases/latest) and open it on your phone. After that, the app offers new versions itself (*Menu → Check for updates*), and Android installs them over the existing app, keeping your documents.

Moving to a new phone, or from an older build: *Menu → Back up library* on the old one, then *Restore from backup* on the new one.

## Building

Android Studio, or `./gradlew assembleDebug`. Requires JDK 17.

## Support

If the app is useful to you, you can [buy me a coffee on Ko-fi](https://ko-fi.com/unpiloted0852).

## Licenses of included software

- [OpenCV](https://opencv.org/) — Apache License 2.0
- Page-finding model DocQuadNet-256 from [MakeACopy](https://github.com/egdels/makeacopy) (converted to ONNX, weights unchanged) — Apache License 2.0
- [Tesseract](https://github.com/tesseract-ocr/tesseract) and its [language data](https://github.com/tesseract-ocr/tessdata_fast), via [Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android) — Apache License 2.0
- AndroidX and Jetpack Compose — Apache License 2.0
