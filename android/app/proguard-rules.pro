# PDF 부품(PdfBox-Android)은 안을 줄이지 않고 그대로 둬요. 줄이면 태블릿에서 열 때 깨질 수 있어요.
-keep class com.tom_roush.** { *; }
-dontwarn com.tom_roush.**
-dontwarn org.bouncycastle.**
-dontwarn com.gemalto.jp2.**
-dontwarn javax.xml.**
-dontwarn org.w3c.**

# 판례 탭 화면이 부르는 앱 쪽 함수(NP.call). 줄이면 이름이 바뀌어 화면에서 못 불러요.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
