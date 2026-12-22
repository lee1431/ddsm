# DDSM Android 1.2 — native maps, delivery SMS and photo MMS composer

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

## SMS and photo MMS
- The driver decides for each completed delivery. Saving delivery proof never sends
  a message by itself. The web accepts a single 010 mobile number only.
- “문자만 바로 발송 (SMS)” sends only the fixed delivery text via the driver's SIM.
  Grant SMS permission and configure the default SMS SIM for this action.
- “배송 사진 첨부하여 문자 앱 열기” uses the system's default SMS/MMS application,
  with a bounded JPEG from the saved delivery proof and a temporary FileProvider
  read grant. It does not send the message. The recipient and text extras depend
  on the receiving app; confirm recipient, text and attachment before pressing Send.
  Direct text permission is not necessary for this composer.
- A date + waybill hash is stored locally before direct submission to prevent
  duplicate sends. The web reads the modem callback status when supported. A
  successful callback is not proof of recipient delivery. Never auto-retry an
  uncertain or failed send. This deduplication is device-local.
- The trusted DDSM top-level HTTPS origin is the only source of the native
  messages. No client secret or server-side SMS account is required.
- Older APKs continue to use the text composer and manual attachment fallback.
  The photo handoff requires the 1.2.0 APK. SMS/MMS rates depend on the carrier.

## Validation
1. Build APK in GitHub Actions (Debug APK). Install it on a test phone.
2. Verify map opens and pans, saved pins/color/grouping, selecting markers after pan,
   order changes, current location, long-press pin assignment, and address editing.
3. Verify changing tabs or showing dialogs/camera hides the native view and it restores.
4. Use a test shipment with your own number; upload a photo, verify completion persists,
   then check text-only send result and photo composer independently. Test SMS
   permission denied, bad/missing number and duplicate completion. Verify the
   default SMS app receives the JPEG; confirm the recipient and body before sending.
   Do not test with real customer numbers.
5. Verify a normal desktop/mobile browser still uses its original JS SDK and manual SMS.
