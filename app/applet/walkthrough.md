# Input History Recording System Audit Walkthrough

This document records the security remediation and verification completed during the independent audit of the Input History Recording System.

# Security Summary

| Finding | Component | Severity | Status | Fix Applied |
| --- | --- | --- | --- | --- |
| Arbitrary key derivation algorithm and unbounded iteration count allowed CPU exhaustion or weak KDF downgrade on backup import | `HistoryBackupManager.kt` | High | Fixed | Enforced exact `PBKDF2WithHmacSHA256` allowlist and bounded `iterations` to `100,000..1,000,000`. |
| Missing null/length validation on backup JSON, salt, IV, and ciphertext caused crashes or weakened decryption checks | `HistoryBackupManager.kt`, `InputHistorySession.kt` | Medium | Fixed | Added null checks for container/payload/items/deletions, enforced 16-byte salt and 12-byte GCM IV lengths, and expanded `sanitizedForImport()` to guard required string fields. |
| Foreign `id` preservation with `REPLACE` conflict strategy let imported backups overwrite unrelated local sessions and attach/overwrite deletion rows | `HistoryBackupManager.kt` | High | Fixed | Wrapped import in a transaction that skips duplicate `lifecycle_id` / exact legacy rows, remaps colliding session IDs to auto-generated IDs, and always remaps deletion `session_id` to the newly inserted session ID. |
| Derived key material and password char arrays were not cleared after encryption/decryption | `HistoryBackupManager.kt`, `HistorySecurityManager.kt` | Low | Fixed | Cleared `PBEKeySpec`, password char arrays, and derived key byte arrays inside `finally` blocks. |
| Vault PIN/password hashing used a single-pass SHA-256 with a hardcoded static salt | `HistorySecurityManager.kt` | High | Fixed | Upgraded to per-user random 16-byte salt with `PBKDF2WithHmacSHA256` (100,000 iterations) in `pbkdf2$<iterations>$<saltHex>$<hashHex>` format, with backward-compatible verification and automatic upgrade of legacy hashes. |
| Production vault silently downgraded to plaintext in-memory storage when `EncryptedSharedPreferences` failed to initialize | `EncryptedPasswordVault.kt` | High | Fixed | Restricted in-memory storage strictly to explicit test mode (`useInMemoryFallbackForTests`); production now fails closed and logs only the non-sensitive exception class name. |
| Diagnostic log files (`capture_diagnostics.jsonl`, `app_events.log`, `last_crash.log`) were not excluded from Auto Backup / device transfer | `backup_rules.xml`, `data_extraction_rules.xml` | Medium | Fixed | Added explicit `<exclude domain="file" ... />` entries for all three diagnostic files across full backup, cloud backup, and device transfer rules. |
| Toolbar Change PIN action skipped the biometric/password re-authentication gate when fingerprint unlock was enabled | `InputHistoryActivity.kt` | Medium | Fixed | Matched the settings dialog guard by calling `authenticateForProtectedAction` before opening the Change PIN dialog when fingerprint unlock is enabled and a credential exists. |
| Pending export password stayed in memory until the next launch callback or GC if destroyed early | `InputHistoryActivity.kt` | Low | Fixed | Cleared `pendingExportPassword` inside `onDestroy()`. |

## PoC Verification

All checks below ran via local JVM Robolectric tests (`./gradlew :app:testDebugUnitTest --console=plain`) using synthetic data and isolated test package names (`org.fossify.keyboard.testapp.*`):

1. **Backup KDF Allowlist & Iteration Bounds:** Verified in `BackupSecurityAndUiAuditTest.backup_rejectsArbitraryKdfAndOutOfBoundsIterations` — `PBKDF2WithHmacSHA1`, `iterations = 50_000_000` (rejected in `< 2000ms`), and `iterations = 1_000` all return `ImportResult.Error`.
2. **Malformed Backup & Length Validation:** Verified in `BackupSecurityAndUiAuditTest.backup_rejectsMalformedJsonAndNullContainer` and `backup_rejectsInvalidSaltAndIvLengthAndWrongPasswordAndTamper` — empty/`"null"`/invalid JSON, 8-byte salt, 8-byte IV, wrong password, and tampered ciphertext all return `ImportResult.Error` without exceptions.
3. **Backup ID Collision & Deletion Hijacking:** Verified in `BackupSecurityAndUiAuditTest.backup_preventsIdCollisionOverwriteAndRemapsDeletions` — an existing local row (`id = 1L`, `"Existing local note"`, deletion `"x"`) remained intact when importing a remote backup with `id = 1L` (`"Imported remote note"`, deletion `"z"`). The remote deletion attached only to the remapped remote session ID, and re-importing the same backup skipped the duplicate `lifecycle_id` (`importedCount == 0`).
4. **Salted PBKDF2 & Legacy Upgrade:** Verified in `BackupSecurityAndUiAuditTest.securityManager_usesSaltedPbkdf2AndUpgradesLegacyHash` — new hashes use `pbkdf2$100000$`, repeated hashes differ due to random salt, legacy SHA-256 hashes verify once and immediately upgrade to PBKDF2, and out-of-bounds stored iterations fail closed.
5. **Vault Fail-Closed Production Behavior:** Verified in `BackupSecurityAndUiAuditTest.encryptedPasswordVault_failsClosedInProductionWhenKeystoreUnavailable` — with test fallback disabled and Keystore unavailable, `storeSecret` does not retain plaintext in memory and `readSecret` returns `null`.
6. **Full Suite & Build Verification:** `SUITES=34 TOTAL=261 PASSED=261 FAILURES=0 ERRORS=0 SKIPPED=0`, `./gradlew :app:assembleDebug` succeeded. Emulator and physical-device verification are `BLOCKED` in this headless environment.
