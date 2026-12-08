# Third-Party Notices

LawPlayer uses the following third-party open-source components.
No GPL, LGPL, or AGPL libraries (such as MuPDF, mpv, or FFmpeg) are included in LawPlayer.

---

## 1. Android App (`android/`)

### PdfBox-Android 2.0.27.0
- Purpose: Reading and writing PDF structure and annotations
- License: Apache License 2.0
- Source: https://github.com/TomRoush/PdfBox-Android
- Maven Central: https://repo1.maven.org/maven2/com/tom-roush/pdfbox-android/2.0.27.0/
- Notice: Used without modifying the upstream library source.

### Bouncy Castle 1.72 (`bcprov`, `bcpkix`, `bcutil-jdk15to18`)
- Purpose: Cryptographic and PDF utility dependency brought in by PdfBox-Android
- License: Bouncy Castle License (MIT-equivalent permissive license)
- License URL: https://www.bouncycastle.org/licence.html

### ZXing core 3.5.4 (`com.google.zxing:core`)
- Purpose: Reading QR codes for device-to-device data transfer
- License: Apache License 2.0
- Source: https://github.com/zxing/zxing
- Maven POM: https://repo1.maven.org/maven2/com/google/zxing/core/3.5.4/core-3.5.4.pom
- Notice: ZXing trademarks and logos are not used as LawPlayer branding.

### Pretendard 1.3.9
- Purpose: UI web font loaded via CDN inside the embedded WebView (`assets/panrye/index.html`)
- Author: Kil Hyung-jin
- License: SIL Open Font License 1.1 (OFL-1.1)
- Source: https://github.com/orioncactus/pretendard

### Android Platform APIs
- `PdfRenderer`, `PdfDocument`, `Storage Access Framework`, `MediaStore`, `Android Keystore`, `MotionPredictor`
- Provided by the Android OS platform (not bundled third-party libraries).

---

## 2. License Texts Reference

- Apache License 2.0: https://www.apache.org/licenses/LICENSE-2.0
- Bouncy Castle License: https://www.bouncycastle.org/licence.html
- SIL Open Font License 1.1: https://openfontlicense.org/open-font-license-official-text/
