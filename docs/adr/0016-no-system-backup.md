# 不参与系统云备份与换机迁移（`allowBackup="false"`）

`AndroidManifest.xml` 一直是 `android:allowBackup="true"`，`dataExtractionRules` / `fullBackupContent` 指向的两份备份规则 XML 却仍是 Android Studio 的模板注释（无任何实际规则）。这等于让系统默认把应用私有数据（`takanashi_user` / `takanashi_rules` / `takanashi_update` 三份 SharedPreferences 与缓存目录 `app_update/` 下已下载的更新安装包）纳入 Google 云备份与设备迁移，与 `README.md` 和 `docs/specs/rename-docs-license.md` 对外声明的「本地数据仅存于设备」失实。应用无账号体系、无跨设备同步，也不提供导出 / 导入，换机迁移的便利不足以换取这份失实。因此决定：`android:allowBackup="false"`，并把两份备份规则改为显式排除全部数据域，作为部分厂商机型忽略该属性的兜底。

## 决定

1. `app/src/main/AndroidManifest.xml` 的 `<application>` 设 `android:allowBackup="false"`；保留 `android:dataExtractionRules` 与 `android:fullBackupContent` 两个属性继续指向下面的两份 XML，使显式排除规则实际生效。
2. `app/src/main/res/xml/data_extraction_rules.xml` 的 `<cloud-backup>` 与 `<device-transfer>` 分别显式 `<exclude>` 全部数据域（`root` / `file` / `database` / `sharedpref` / `external` 及其 `device_*` 对应项）；`app/src/main/res/xml/backup_rules.xml` 同样显式 `<exclude>` 全部数据域（`root` / `file` / `database` / `sharedpref` / `external`）。不再保留模板注释。
3. `README.md`「隐私与免责声明」与 `docs/specs/rename-docs-license.md` §7.2 同步表述：本地数据仅存于设备，应用不参与 Android 云备份与换机迁移，也不提供导出 / 导入；`takanashi_update` 与 `app_update/` 更新安装包纳入「本地数据」的描述范围，并指向「我的 → 清除全部本地数据」入口。
4. 本决定**显式取代 ADR-0011 后果段**中「两份备份规则在 12 上均已就绪，无需额外处理」一句：备份规则在 Android 12 上不是「就绪」，而是被本次决定关闭并显式排除。按 #152 先例不重写 ADR-0011 原文，以本 ADR 记录取代关系。

## Considered Options

- **保持 `allowBackup="true"` 并写显式 `<include>` / `<exclude>`**：被否决——云备份会让应用私有数据离开设备，必须改写「本地数据仅存于设备」的隐私声明，且需要另定「哪些数据该进云」的产品规则；本应用无账号与同步，收益接近零。
- **保持 `allowBackup="true"` 与模板 XML 不变**：被否决——等于全量云备份 + 换机迁移，与 README 的既有声明直接冲突。
- **只把 `allowBackup` 设为 `false`，删掉两个 XML 属性与文件**：被否决——部分厂商机型的换机迁移仍可能在 `allowBackup="false"` 时执行，保留显式排除规则作兜底成本极低；两份 XML 也继续作为未来若开放备份时的唯一规则落点。
- **提供导出 / 导入本地数据文件作为迁移手段**：被否决——不在本图范围，且需要另定格式、权限与安全边界。

## Consequences

- `README.md:40`、`docs/specs/rename-docs-license.md:158` 修订为「不参与 Android 云备份与换机迁移」；`GLOSSARY.md` 新增 **本地数据** 词条。
- 应用内「我的 → 清除全部本地数据」为唯一的本地数据整体清除入口：清空三份 SharedPreferences、取消在途更新下载并删除 `cacheDir/app_update/`，随后重启回首次启动引导页；图片缓存不包含在内，保留独立的「清理图片缓存」按钮。
- 换机后不再恢复偏好 / 收藏 / 播放记录 / 搜索历史 / 已安装规则：用户需在新设备重新安装规则；这是换取隐私声明属实的显式取舍。
- 两份备份规则 XML 在 `allowBackup="false"` 下不会触发备份流程，只作为厂商忽略该属性时的兜底；若未来开放备份，需重写本 ADR 与相应规则。
