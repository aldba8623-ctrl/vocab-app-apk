# vocab-app-apk

تطبيق أندرويد مبني بـ Kotlin وHTML (واجهة `VocabApp`)، مع خط بناء مؤتمت عبر GitHub Actions لإنتاج نسخة Debug تجريبية.

## البيئة والبناء (CI/CD)
- **ملف سير العمل:** `.github/workflows/build-apk.yml` (يُشغَّل عند الدفع إلى `main` أو يدويًا عبر `workflow_dispatch`).
- **الأدوات:** `ubuntu-latest`، Java 17 (Temurin)، Android SDK (`platform-tools`، `android-34`، `build-tools;34.0.0`)، Gradle 8.7.
- **مراحل التنفيذ:**
  1. تهيئة الأدوات والكاش عبر `gradle/actions/setup-gradle@v4`.
  2. التحقق من وجود Gradle Wrapper.
  3. تشغيل اختبارات الوحدة (`testDebugUnitTest`) ثم إعادة فحصها في وضع الأوفلاين (`testDebugUnitTest --offline`).
  4. بناء الحزمة (`assembleDebug`) ورفع `app/build/outputs/apk/debug/app-debug.apk` كـ Artifact باسم `vocab-app-apk`.

## التحميل والتجربة
- يُنصح بتحميل `vocab-app-apk` من تبويب **Actions** (أو إرفاقه كإصدار تجريبي في **Releases**).
- النسخة الحالية **Debug** مخصصة للاختبار والتثبيت المباشر، وليست موقّعة للنشر على المتاجر الرسمية.

## ملاحظات الحالة
- **الكاش:** يعتمد على `setup-gradle@v4` مع استعادة وحفظ تلقائيين وتنظيف للملفات القديمة.
- **تحذير معروف:** يظهر تحذير تقادم `Node.js 20` مرتبط بـ `gradle/actions/setup-gradle@v4` (مع إجبار `actions/upload-artifact@v5` على Node.js 24 ضمن التنبيه نفسه) ولا يعطّل البناء أو الاختبارات.
