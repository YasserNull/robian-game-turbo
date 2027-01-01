# البيئة الافتراضية: لماذا تكرش التطبيقات، ومن حلّها

**الأساس:** كود فرع `crash-by-crash` (`68c4ff0`) مقارنًا بمصدر أندرويد 14 و16 QPR2 و17 QPR2.
**الحد:** كل شيء هنا بالقراءة. لم يُشغَّل أي شيء على جهاز.

- **مؤكد** = مقروء في الكود أو في مصدر أندرويد.
- **مفترض** = استنتاج يحتاج تجربة.
- **مجهول** = لا دليل عندي.

المسارات المختصرة تبدأ من `blackbox/Bcore/src/main/java/top/niunaijun/blackbox/`، وما يبدأ بـ`cpp/` من `blackbox/Bcore/src/main/`.

## 1. الخلاصة

تشخيصك صحيح: السبب ليس الحقن. لكنه ليس «خدمات ناقصة» فقط. هي أربعة أنواع:

1. **وظائف مُسكتة:** الخطاف يرجع «نجح» ولا ينفذ شيئًا. التطبيق ينتظر شيئًا لن يحدث.
2. **أجوبة بنوع خاطئ أو مخترعة:** تنتج كراشًا بعيدًا عن السبب الحقيقي.
3. **هوية خاطئة:** يصل إلى أندرويد اسم الضيف مع UID المضيف، فيرمي `SecurityException`.
4. **خطافات ميتة:** 23 خطافًا مسجلًا لا يُركَّب أبدًا، فالحماية التي تظنها موجودة غير موجودة.

**هل حلّها أحد؟** لا يوجد حل كامل مفتوح المصدر. الأقرب هو VirtualApp التجاري، بسجل تغييرات فيه نحو 768 بندًا عبر سنوات. الحل الواقعي: إصلاح العيوب أدناه، ثم أداة تكشف الجديد آليًا مع كل إصدار أندرويد.

## 2. العيوب، بترتيب الأثر

| # | العيب | الدليل | ما يراه المستخدم | الإصلاح | الجهد |
|---|---|---|---|---|---|
| 1 | `GameManager.getGameMode()` بلا بروكسي | العميل يرسل `mContext.getPackageName()`، والخدمة تطلب `MANAGE_GAME_MODE` إن لم يطابق الاسم الـUID | `SecurityException` في لعبة مثبتة ومصنّفة «لعبة» تسأل عن وضع اللعب (أندرويد 12+) | بروكسي لخدمة `game` يجيب محليًا بـ`STANDARD` | صغير |
| 2 | المنبهات لا تعمل | `fake/service/IAlarmManagerProxy.java`: خطاف `set` يرجع `0` | لا تنبيهات، لا مهام مؤجلة، خدمات تنتظر للأبد | تمرير الطلب باسم المضيف، مع البند 4 | متوسط |
| 3 | `PendingIntent.send()` لا يرسل | `fake/service/IActivityManagerProxy.java:789` يرجع `0` | أزرار وردود بين مكونات التطبيق لا تفعل شيئًا | تمرير الاستدعاء للنظام | صغير |
| 4 | `PendingIntent` للبث والخدمات لا يصل للضيف | `fake/service/IActivityManagerProxy.java:641`: يعيد كتابة نوع `ACTIVITY` فقط | زر الإشعار أو المنبه يذهب للتطبيق الحقيقي في الهاتف أو يضيع | تغليف `BROADCAST` و`SERVICE` في `ProxyBroadcastReceiver` و`ProxyService` | متوسط |
| 5 | مراقبة المحتوى لا تعمل | `fake/service/context/ContentServiceStub.java`: `registerContentObserver` و`notifyChange` يرجعان `0` | قوائم لا تتحدث، ومعرض وإعدادات لا يتابعان التغيير | سجل مراقبين داخلي لمزودي الضيف، وتمرير الباقي للنظام | متوسط |
| 6 | الخدمة الأمامية وهمية | رمز الخدمة من عندنا، فـ`findServiceLocked` في أندرويد يرجع `null` ولا يفعل شيئًا | لا إشعار، والموسيقى والمكالمات والتحميل تُقتل في الخلفية | قسم 5 | كبير |
| 7 | إتلاف وسائط المزودات | `fake/service/context/providers/ContentProviderStub.java`: أي `String` ليس Authority لنظام يُستبدل باسم الحزمة | فتح الملفات ومشاركتها يفشل: `mode="r"` يصير اسم حزمة | تعديل وسيط الحزمة فقط حسب توقيع الدالة | صغير |
| 8 | نوع خاطئ في AppOps | `fake/service/IAppOpsManagerProxy.java:123`: `noteOperation` يرجع `Integer` والمطلوب `SyncNotedAppOp` | `ClassCastException` (أندرويد 12+) | بناء `SyncNotedAppOp` صحيح | صغير |
| 9 | قيم مخترعة وتنفيذ مكرر | `fake/service/IActivityManagerProxy.java:112-135`: `false` أو `null` عند `SecurityException`، ومع غيره **يستدعي الدالة مرة ثانية** | كراش بعيد عن سببه، وعمليات تتكرر | قسم 4 | صغير |
| 10 | شبكة وهمية | `fake/service/IConnectivityManagerProxy.java:369`: يصنع `new Network(1)` عندما لا توجد شبكة | `NoRouteToHostException` بدل «لا يوجد إنترنت» | إرجاع `null` كما يفعل أندرويد | صغير |
| 11 | `getCanonicalPath` غير محوّل على أندرويد 15+ | `cpp/Hook/UnixFileSystemHook.cpp:76` يبحث عن توقيع قديم؛ الجديد فيه `boolean` إضافي | مساران مختلفان للملف نفسه | توقيع ثانٍ حسب الإصدار | صغير |
| 12 | مسار `/data/data/<الحزمة>` المكتوب في الكود الأصلي | `cpp/Utils/SandboxPaths.cpp`: التحويل في libc لمسارات التخزين الخارجي فقط | مكتبة أصلية لا تجد ملفاتها | إضافة القاعدة إلى التحويل نفسه | متوسط |
| 13 | قفل الإيقاظ مُسكت | `fake/service/IPowerManagerProxy.java:34-38` | تحميل أو مزامنة تتوقف والشاشة مطفأة | تمرير باسم المضيف | صغير |
| 14 | البصمة | العميل يرسل اسم الضيف، و`AuthService` يفحص `OP_USE_BIOMETRIC` بالاسم والـUID | رفض المصادقة | بروكسي لخدمة `auth` | صغير |

كل البنود مؤكدة بالقراءة. عمود «ما يراه المستخدم» **مفترض** حتى يُجرَّب.

**تجربة صغيرة أجريتها** على JVM (ليست ART): بروكسي يرجع `Integer` لدالة ترجع كائنًا يعطي `ClassCastException`، ويرجع `null` لدالة ترجع `int` أو `boolean` يعطي `NullPointerException`. هذا يطابق البندين 8 و9.

**فرضية تستحق التجربة:** خدمات Google الافتراضية «لا تسجّل أبدًا» (Android ID يبقى 0). هي تعتمد على المنبهات و`PendingIntent`، وكلاهما مُسكت (البنود 2 و3 و4). قد يكون هذا جزءًا من السبب. **مفترض.**

### الخطافات الميتة

`fake/hook/ClassInvocationStub.java:46` يخرج فورًا إذا رجع `getWho()` قيمة `null`. هذه الـ23 كلها كذلك:

`AndroidId` · `ApkAssets` · `AudioRecord` · `Authentication` · `ClassLoader` · `DeviceId` · `FeatureFlagUtils` · `FileSystem` · `IAttributionSource` · `IContentProvider` · `ISettingsProvider` · `ISettingsSystem` · `ISystemSensorManager` · `IXiaomiAttributionSource` · `IXiaomiMiuiServices` · `IXiaomiSettings` · `LevelDb` · `MediaRecorderClass` · `MediaRecorder` · `ReLinker` · `ResourcesManager` · `SQLiteDatabase` · `SystemLibrary`

ومعها `cpp/Hook/FileSystemHook.cpp`: يبحث عن `open` و`open64` ولا يركّب شيئًا.

**الاقتراح:** احذفها بدل إصلاحها. بعضها «يتعافى من الكراش»، وهذا في قائمة «جُرِّب وفشل» عندك.

### ما ليس مشكلة (صححته أثناء المراجعة)

ظننت أولًا أن كل خدمة بلا بروكسي ستفشل. هذا خطأ: `utils/compat/ContextCompat.java` يضع اسم المضيف في `mOpPackageName`، والسياقات المشتقة ترثه. لذلك الحافظة و`UsageStats` و`TelephonyRegistry` و`CompanionDevice` ترسل اسمًا صحيحًا أصلًا.

الخطر فقط في العملاء الذين يستخدمون `getPackageName()`. من فحص أكثر من 40 عميلًا في أندرويد 16 QPR2، الأهم بلا معالجة:

- **للألعاب والتطبيقات:** `GameManager`، `BiometricPrompt`، `UsbManager`، `MediaProjectionManager`، `GrammaticalInflectionManager`.
- **أقل شيوعًا:** `SliceManager`، `CrossProfileApps`، `BackupManager`، `PrintManager`، `StatusBarManager.requestAddTileService`، `PeopleManager`.

وكذلك الـ APK المقسّم: عند تثبيت تطبيق موجود في الهاتف تُنسخ `splitSourceDirs` من النظام، فهي تعمل. الناقص: مكونات معرّفة داخل Split لا تُقرأ (يُحلَّل الأساس فقط)، و`splitNames` لا يُملأ، والتثبيت من ملف يقبل APK واحدًا.

## 3. من حلّ المشكلة؟

| المشروع | الحالة | المفيد لنا |
|---|---|---|
| [VirtualApp](https://github.com/asLody/VirtualApp) | تجاري؛ الكود العام متوقف منذ 2017 | سجل التغييرات قائمة أعطال جاهزة حتى أندرويد 17: فحص اسم الحزمة في `startService`، حالة `stopService`، `IJobCallback`، خلط الإشعارات بين الضيوف، إلغاء كل المنبهات |
| [NewBlackbox PR #66](https://github.com/ALEX5402/NewBlackbox/pull/66) | مفتوح؛ أحد المجربين قال إنه لم يعمل | يحذف `new Network(1)` ويسميه سبب `NoRouteToHostException`، ويربط عملية WebView المعزولة، ويصلح انتظارًا بلا نهاية في `BProcessManagerService` |
| [makrand999/NewBlackbox](https://github.com/makrand999/NewBlackbox) | Apache-2.0 | **يمرر المنبهات للنظام** باسم المضيف بدل إسكاتها (قرأته ولم أجربه)؛ يختار بين GMS المضيف وmicroG داخلي. لم يصلح `sendIntentSender` ولا AppOps |
| [BlackBoxReborn](https://github.com/zuowangdao207/BlackBoxReborn) | نشط | يمنع `StackOverflow` في `PropertyInvalidatedCache` على أندرويد 17، ويعيد محاولة `bindApplication`. المنبهات والمراقبون ما زالوا مُسكتين |
| [SpaceCore](https://github.com/FSpaceCore/SpaceCore) | المحرك مغلق | فكرة: قواعد توافق لكل تطبيق في ملف إعدادات |
| [twoyi](https://github.com/twoyi/twoyi) | مؤرشف 2023 | اتجاه مختلف: نظام أندرويد شبه كامل داخل عملية |

قارنت ملفات المنبهات والمراقبين و`PendingIntent` وAppOps في NewBlackbox وmakrand999 وBlackBoxReborn مباشرة. أما PR #66 فقرأت وصفه لا كوده، وVirtualApp سجل تغييراته فقط.

**البحث العلمي:** لم أجد ورقة عن كراشات التوافق تحديدًا. القريب:

- [Parallel Space Traveling](https://www.cs.ucr.edu/~heng/pubs/sacmat2020.pdf) (SACMAT 2020): فحص 160 تطبيقًا مضيفًا، والجمع بين التوافق والأمان صعب.
- [Android Malware in App-Virtualization's Clothing](https://secsys.fudan.edu.cn/_upload/article/files/7c/a2/8acaf6284f31b41951d0f33a24e8/cb6d2857-e6ae-4c8c-af55-5485f999d704.pdf) (CCS 2020): طبقة البروكسي هي قلب هذه المحركات.
- [Mascara](https://arxiv.org/pdf/2010.10639): قرأت ملخصها فقط.

## 4. ثلاثة اتجاهات للحل

**أ. التقليدي: بروكسي لكل خدمة (الوضع الحالي).** سهل لكل عطل، لكن أندرويد يتغير كل ثلاثة أشهر والقائمة لا تنتهي.

**ب. من عالم قواعد البيانات والـ RPC: عقد يُفحص آليًا.** ملفات AIDL في أندرويد عقد مكتوب. سكربت يقارن خطافاتنا بها في كل إصدار ويقول:

- خطاف لدالة غير موجودة.
- نوع رجوع لا يطابق العقد (يكشف البند 8).
- دالة تستقبل اسم حزمة ولا يعالجها أحد.
- خطاف يرجع قيمة ثابتة ولا ينادي النظام (يكشف البنود 2 و3 و5 و13).

جربت نموذجًا أوليًا: مسح الكود في ثوانٍ وأخرج القوائم التي بُني عليها هذا التقرير. وجد 517 دالة بلا خطاف تستقبل اسم حزمة، وهذا **حد أعلى** لا عدد أعطال، للسبب المذكور في قسم «ما ليس مشكلة».

ومعه طبقة هوية واحدة: بدل تعديل الاسم في كل بروكسي، يُعدَّل وسيط الحزمة و`AttributionSource` والـUID في `BinderInvocationStub` بجدول مولّد من AIDL.

**ج. العكسي: لا تجعل التطبيق افتراضيًا أصلًا.** المشروع عنده ذلك:

- **فوق اللعبة بـ Shizuku** أو **APK مرقّع** أو **الموديول**: التطبيق يعمل في نظامه الطبيعي، فلا توجد هذه المشاكل.
- **نسخة ثانية من التطبيق:** ملف تعريف `CLONE` عبر `pm create-user` من Shizuku. أدوات مثل [CloneCat](https://github.com/AhmetCanArslan/CloneCat) تفعلها، لكن النتائج تختلف حسب الشركة، و[تقرير على Pixel 10 Pro Fold](https://github.com/udmodz0/adb-cloner/issues/4) يذكر فشل التشغيل.
- **طبقات رسوم رسمية:** `gpu_debug_layer_app` تحتاج تطبيقًا يسمح بها في الـ Manifest، فهي تنفع مع الـ APK المرقّع فقط ([التوثيق](https://developer.android.com/ndk/guides/rootless-debug-gles)).

**اختياري: ب للإصلاح، وج كخيار أول للمستخدم.** البيئة الافتراضية تبقى لما لا يعمل بغيرها. السبب: ب يحوّل العمل من مطاردة كراشات إلى قائمة معروفة، وج يزيل المشكلة حيث يمكن.

### قاعدة القيم الآمنة

- استثناء أندرويد يمر كما هو بنوعه الأصلي. VirtualApp سجّل أن تغيير نوع الاستثناء يكسر تطبيقات (بند 736).
- لا تُنادى دالة مرتين أبدًا.
- إن لزم جواب محلي، يُبنى حسب `method.getReturnType()` ويُسجَّل.

## 5. الخدمات الأمامية

المشكلة طبقتان، وإصلاح الأولى وحدها يكشف الثانية:

1. رمز الخدمة من `ActiveServices` عندنا لا يعرفه أندرويد، فالطلب يُهمل بصمت.
2. لو مررنا الرمز الصحيح: `ProxyService$P0..P49` بلا `foregroundServiceType`، فيرمي أندرويد `MissingForegroundServiceTypeException` لأن التطبيق يستهدف 36.

**الخطة:**

1. خدمات وكيلة بنوع معرّف لكل نوع شائع.
2. ربط خدمة الضيف بخدمة وكيلة حقيقية، وتمرير رمزها واسمها.
3. ترجمة نوع الضيف إلى نوع الوكيل. الأذونات الموجودة: `location`، `dataSync`، `mediaPlayback`، `connectedDevice`، `health`، `remoteMessaging`، `specialUse`. الناقصة: `microphone`، `camera`، `phoneCall`، `mediaProjection`.

## 6. خدمات Google

| الخيار | الميزة | العيب |
|---|---|---|
| GMS داخلي (الحالي) | عزل كامل | لا يسجّل الجهاز، والكثير محجوب بلا حساب |
| تمرير إلى GMS المضيف | يعمل بحساب الهاتف | يجب تبديل اسم الحزمة داخل `IGmsServiceBroker.getService`، والتوقيع لا يطابق، فتفشل خدمات تتحقق منه |
| microG داخلي | مفتوح وقابل للإصلاح | يحتاج تزييف توقيع داخل البيئة، وPlay Integrity القوي يفشل |

**اقتراحي:** أصلح البنود 2–5 أولًا ثم أعد القياس، لأن GMS يعتمد عليها. بعدها فقط قرر. لا أجد دليلًا على أن أحدًا يجتاز `STRONG_INTEGRITY` داخل بيئة كهذه.

**تنبيه:** أنظمة الحماية تكشف هذه البيئات عمدًا. [Tencent ACE](https://intl.cloud.tencent.com/document/product/1018/30303) يذكر VirtualApp وParallel Space بالاسم (ادعاء الشركة نفسها)، و[استوديو لعبة](https://guardiantales.com/news/4673) أوقف حسابات بسببها. هذا ليس عطلًا يُصلح، ويستحق تحذيرًا في الواجهة.

## 7. خطة العمل

| المرحلة | العمل | كيف نعرف أنها نجحت |
|---|---|---|
| 1 | البنود 1 و3 و7 و8 و9 و10 و11: صغيرة ومستقلة، كل واحد في commit | تطبيق ضيف تجريبي ينادي كل API ويقارن النتيجة بتشغيله خارج البيئة |
| 2 | البنود 2 و4 و5 و13 | منبه بعد دقيقة، زر إشعار، `ContentObserver` يعمل |
| 3 | سكربت فحص العقد في `./gradlew test` | يفشل البناء عند خطاف بنوع خاطئ |
| 4 | الخدمات الأمامية | `dumpsys activity services` يظهر `isForeground=true` |
| 5 | حذف الخطافات الميتة، ثم إعادة قياس GMS | لا تغيّر في السلوك، ثم قرار القسم 6 |

**تطبيق الضيف التجريبي هو الأهم.** من دونه يُختبر كل إصلاح على تطبيقات مغلقة لا نعرف ماذا تنتظر.

## 8. ما لا أعرفه

- أي عيب يسبب أكبر عدد من الكراشات عندك. يحتاج سجلات من جلسات حقيقية: أرسل تقارير `GuestCrash` لعدة تطبيقات ونرتب على أساسها.
- هل عملية WebView المعزولة تفشل عندنا كما في PR #66. لا يوجد في الكود ما يعالجها.
- سلوك أجهزة Xiaomi وSamsung: المقارنة كانت بـ AOSP فقط.
- أثر `ACCESS_LOCAL_NETWORK` في أندرويد 17: الإذن ناقص في الـ Manifest، وقد تحتاجه ألعاب الشبكة المحلية.
