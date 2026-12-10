# دليل التثبيت خطوة بخطوة — Raspberry Pi 5

> **قاعدة ثابتة:** لا يُهيَّأ أي قرص قبل أن ترسل تقرير الفحص (الخطوة 0) وتوافق عليه.
> كل السكربتات آمنة لإعادة التشغيل، وتشرح ما ستفعله قبل فعله.

## قبل البدء (على كمبيوتر التطوير)
1. ثبّت **Raspberry Pi OS Lite (64-bit)** على بطاقة microSD عبر **Raspberry Pi Imager**. في الإعدادات المتقدمة (⚙):
   - Hostname: `sinjar-pi`.
   - فعّل SSH، والأفضل اختيار "Allow public-key authentication only" مع لصق مفتاحك العام.
   - اسم المستخدم: مثلاً `pi`.
2. صل Pi بالراوتر بكابل Ethernet، وصل قرص SSD (وقرص النسخ الاحتياطي إن وُجد)، ثم شغّله بمحوّل 27W الرسمي.
3. انسخ مجلد الأدوات إلى Pi:
   ```bash
   scp -r SecretOfSinjar/Tools/RaspberryPi pi@sinjar-pi.local:~/sinjar-tools
   ssh pi@sinjar-pi.local
   cd ~/sinjar-tools
   ```

## الخطوة 0 — الفحص (قراءة فقط، لا يغيّر شيئاً)
```bash
sudo ./00_inspect.sh
```
**أرسل لي الملف `inspect-report-*.txt`** الذي ينتجه. سنحدد منه معاً:
- اسم كل قرص ورقمه التسلسلي.
- هل على القرص بيانات يجب حفظها أولاً.
- صحة الطاقة والحرارة وسرعة الشبكة.

## الخطوة 1 — تجهيز الأقراص ⚠ (بعد موافقتك فقط)
```bash
# تجربة جافة: تعرض القرص ومحتواه والأوامر، ولا تغيّر شيئاً
sudo ./10_prepare_ssd.sh --role data --device /dev/nvme0n1 --serial <SERIAL>
# التنفيذ الفعلي: يطلب منك كتابة ERASE <SERIAL> يدوياً
sudo ./10_prepare_ssd.sh --role data --device /dev/nvme0n1 --serial <SERIAL> --execute
# قرص النسخ الاحتياطي (قرص منفصل)
sudo ./10_prepare_ssd.sh --role backup --device /dev/sda --serial <SERIAL2> --execute
```

## الخطوة 2 — الحزم والمجلدات
```bash
sudo ./20_base_setup.sh     # التشغيل الأول ينسخ /etc/sinjar/sinjar.conf ويتوقف
sudo nano /etc/sinjar/sinjar.conf   # راجع ADMIN_USER وLAN_SUBNET وGITEA_VERSION
sudo ./20_base_setup.sh     # ينشئ الهيكل على SSD
```

## الخطوة 3 — تأمين الدخول
```bash
sudo ./30_secure_access.sh
```
بعدها افتح نافذة جديدة وتأكد أن `ssh pi@sinjar-pi.local` يعمل **قبل** إغلاق النافذة القديمة.

## الخطوة 4 — خادم Git (Gitea)
```bash
sudo ./40_install_gitea.sh
```
بعد ذلك:
1. أنشئ حساب المدير بالأمر الذي يطبعه السكربت.
2. ادخل إلى `http://sinjar-pi.local:3000`.
3. أضف مفتاح SSH، ثم أنشئ المستودع الخاص `secret-of-sinjar`.

## الخطوة 5 — النسخ الاحتياطي
```bash
sudo ./50_setup_backups.sh
sudo cat /etc/sinjar/restic-password      # ⚠ احفظها في مدير كلمات السر أو على ورق
sudo sinjar-backup.sh                     # أول نسخة الآن
sudo sinjar-restore-test.sh               # إثبات أن الاسترجاع يعمل
sudo sinjar-health.sh                     # تقرير الصحة
```

## ربط كمبيوتر التطوير
```bash
git lfs install
cd SecretOfSinjar
git init -b main            # إن لم يكن مستودعاً مستقلاً بعد
git remote add pi ssh://git@sinjar-pi.local:2222/hasso/secret-of-sinjar.git
git add . && git commit -m "Initial import"
git push -u pi main
```
**رفع الأصول إلى الأرشيف** (عبر SFTP بالمفتاح: WinSCP أو FileZilla أو rsync):
```bash
rsync -av --progress ./Saeed_v001/ pi@sinjar-pi.local:/srv/sinjar/archive/characters/saeed/work/
```

## الاختبارات (على أي جهاز Linux، لا تلمس الأقراص)
```bash
sudo ./tests/run_tests.sh
```

## أوامر سريعة
| الغرض | الأمر |
|---|---|
| حالة النظام | `sudo sinjar-health.sh` |
| نسخة الآن | `sudo sinjar-backup.sh` |
| قائمة النسخ | `sudo bash -c 'source /etc/sinjar/sinjar.conf; export RESTIC_REPOSITORY RESTIC_PASSWORD_FILE; restic snapshots'` |
| موعد النسخة القادمة | `systemctl list-timers sinjar-backup.timer` |
| سجل Gitea | `journalctl -u gitea -n 50` |
