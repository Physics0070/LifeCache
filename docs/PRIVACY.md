# Privacy and threat model

| Question | Answer | How to check |
|---|---|---|
| Can it upload data? | The APK requests no INTERNET permission | `aapt2 dump permissions app-release.apk` |
| What can it read? | Files the user picks; device calendar only after permission | Import screen |
| Location? | GPS only while the app is open and you pressed Start; a bar shows it; leaving the app stops it | Vault |
| Map requests? | None; the map is drawn on the phone | Airplane mode |
| Background collection? | None | No service or receiver of its own collects data |
| Cloud backup? | Disabled in the manifest | `allowBackup=false`, data extraction rules |
| Where is data stored? | App-private storage and a Room database | Privacy screen |
| Deletion | One source or everything; conclusions are recomputed | Privacy screen |

## Threats considered
- **Malicious file:** 20 MB limit, XML DOCTYPE rejected, binary text rejected, images size-bounded before decoding.
- **Prompt injection:** no generative model is used, so imported text cannot give instructions.
- **False corroboration:** near-identical items within two minutes count once.
- **Forged evidence:** not detected. A hash only proves the file did not change after import.
- **Unlocked or rooted phone:** data is not separately encrypted beyond Android's own storage protection.
- **Other people's data:** chats and photos can contain it. Only import what you are allowed to keep.

## Audit, 3 Dec
- Release APK permissions: calendar, fine and coarse location, media location. No INTERNET, no background location.
- No logging calls in app code. No export feature. Backup disabled. Sample and personal data are queried separately.
- **Data is not encrypted by the app.** Android's own storage protection applies.
