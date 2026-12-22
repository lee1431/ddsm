# DDSM Android 1.3 — native maps and one-button photo MMS composer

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

## One-button photo MMS
- Saving delivery proof never sends a message. The driver decides per delivery.
  The web validates one 010 mobile or 050 forwarding number before opening the composer.
  050 forwarding services may not support SMS/MMS; verify delivery in the SMS app.
  050 composition requires Android 1.4.1 or later.
- The completion dialog has one action to open the default SMS/MMS app, plus a
  close action. The delivery photo is attached; an optional receipt is included
  as a second image. Existing completion evidence can also be reopened from the
  server; a failed receipt lookup is not treated as an absent receipt.
- One image uses ACTION_SEND; two images use ACTION_SEND_MULTIPLE with two
  FileProvider URI read grants. Delivery JPEGs are bounded to 300 KiB and
  receipt JPEGs to 600 KiB. No generic app chooser or direct message delivery.
- The driver must confirm the recipient, text and image(s) in the messaging app
  and press Send. Receiving apps may ignore some extras or limit MMS size.
- Direct SMS UI, permissions and receiver are no longer enabled in 1.3.
  Only the trusted DDSM top-level HTTPS origin may request the native composer.
- Older APKs retain the one-image behavior; the two-image feature deliberately
  requires a 1.3.0 APK to avoid silently omitting receipts. Web clients use their
  manual SMS composer and must attach images manually. No server API change.

## Validation
1. Build APK in GitHub Actions (Debug APK). Install it on a test phone.
2. Verify map opens and pans, saved pins/color/grouping, selecting markers after pan,
   order changes, current location, long-press pin assignment, and address editing.
3. Verify changing tabs or showing dialogs/camera hides the native view and it restores.
4. Use a test shipment with your own number. Verify a completion without a
   receipt opens one JPEG; with a receipt opens two JPEGs. Reopen a historical
   proof, verify receipt lookup and both attachments. Verify invalid mobile
   numbers, skip, and repeated button presses don't open/send unexpectedly.
5. Verify a normal desktop/mobile browser still uses its original JS SDK and manual SMS.
