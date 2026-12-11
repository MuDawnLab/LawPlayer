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

### Fonts bundled in the app (`android/app/src/main/assets/fonts/`)
All fonts below are licensed under the SIL Open Font License 1.1 (OFL-1.1). A copy of each license is included next to the font files (`OFL-*.txt`). The fonts are bundled unmodified and are not sold separately.

- Pretendard 1.3.9 (`Pretendard-Regular/Medium/SemiBold/Bold.otf`)
  - Purpose: App UI font and text box font
  - Copyright (c) 2021, Kil Hyung-jin, with Reserved Font Name Pretendard
  - Source: https://github.com/orioncactus/pretendard
- Nanum Gothic (`NanumGothic-Regular/Bold/ExtraBold.ttf`), Nanum Myeongjo (`NanumMyeongjo-Regular/Bold/ExtraBold.ttf`), Nanum Pen Script (`NanumPenScript-Regular.ttf`)
  - Purpose: PDF text box fonts
  - Copyright (c) 2010, NHN Corporation, with Reserved Font Names Nanum, Naver Nanum, NanumGothic, NanumMyeongjo, NanumBrush, NanumPen
  - Source: https://github.com/google/fonts (`ofl/nanumgothic`, `ofl/nanummyeongjo`, `ofl/nanumpenscript`)
- Noto Sans KR (`NotoSansKR-VF.ttf`)
  - Purpose: PDF text box font
  - Copyright 2014-2021 Adobe, with Reserved Font Name 'Source'
  - Source: https://github.com/google/fonts (`ofl/notosanskr`)
- Noto Serif KR (`NotoSerifKR-VF.ttf`)
  - Purpose: PDF text box font
  - Copyright 2012 Google Inc.
  - Source: https://github.com/google/fonts (`ofl/notoserifkr`)

### Android Platform APIs
- `PdfRenderer`, `PdfDocument`, `Storage Access Framework`, `MediaStore`, `Android Keystore`, `MotionPredictor`
- Provided by the Android OS platform (not bundled third-party libraries).

---

## 2. License Texts Reference

- Apache License 2.0: https://www.apache.org/licenses/LICENSE-2.0
- Bouncy Castle License: https://www.bouncycastle.org/licence.html
- SIL Open Font License 1.1: https://openfontlicense.org/open-font-license-official-text/
