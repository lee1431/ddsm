# DDSM Android 1.1 — native maps and delivery SMS

This update requires **both** the Android repository and the matching web changes in
`lee1431/stance/ddsm`. Deploy the web changes first; regular browsers and old APKs
keep the existing browser map and manual SMS behavior. No server API change is required.

## Map setup
- NAVER Maps Android SDK 3.22.1 is used by a native MapView. The default public key
  ID is the existing browser key ID; it will only work if the corresponding Naver
  Cloud Maps application has Mobile Dynamic Map enabled and Android package
  `com.llsshh.ddsm` registered.
- To use a different public key ID, set repository Actions variable
  `NAVER_MAP_KEY_ID` or pass `-PNAVER_MAP_KEY_ID=...` when building. Do not place an
  API secret in the APK.
- Existing verified coordinates are used directly. Missing coordinates are looked
  up with Android Geocoder and checked against the web address validation rules.
  Devices without a suitable geocoder may require manually assigning a pin.
- The existing map action controls are kept in a strip below the native map;
  long press assigns a location and tapping a marker opens the order/edit/route/
  completion menu. Native camera preview is used in address editing too.

## SMS
- Grant SMS permission and configure the default SMS SIM on the phone.
- After the photo + completion endpoint returns successful persisted completion, the
  native app submits one text-only notification to the recipient's mobile phone.
- Settings > 배송완료 자동 문자 can turn this off. The original manual SMS flow remains
  available for photos, payment requests and missing permission/number.
- A date + waybill hash is stored locally before submission to prevent automatic
  duplicate sends, including after reopening or undoing a stop on the same device.
  An uncertain or failed submission is never retried automatically. This is
  device-local, not cross-device/server deduplication.
- Sending uses the driver's SIM; carrier charges may apply. An SMS sent callback
  indicates submission outcome, not proof of recipient delivery.
- Native messages are accepted only from the DDSM top-level HTTPS origin. No client
  secret or server-side SMS account is required.

## Validation
1. Build APK in GitHub Actions (Debug APK). Install it on a test phone.
2. Verify map opens and pans, saved pins/color/grouping, selecting markers after pan,
   order changes, current location, long-press pin assignment, and address editing.
3. Verify changing tabs or showing dialogs/camera hides the native view and it restores.
4. Use a test shipment with your own number; upload a photo, verify completion persists,
   then check send result. Test SMS permission denied, disabled setting, bad/missing
   number and duplicate completion. Do not test with real customer numbers.
5. Verify a normal desktop/mobile browser still uses its original JS SDK and manual SMS.
