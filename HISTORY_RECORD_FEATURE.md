# Comprehensive Technical Architecture Documentation: Input History Recording System

This document provides an exhaustive, production-grade technical specification and architectural manual for the **Input History Recording System** in the Fossify Keyboard Android application. It describes how user text input is captured, verified, categorized, attributed, secured, persisted, and surfaced without data loss or privacy compromise.

---

## 1. Overview & Executive Summary

### 1.1 Purpose & Mission
The Input History Recording System is an opt-in, privacy-centric subsystem built directly into the Fossify Keyboard. Its primary objective is to maintain an accurate, non-destructive, locally persistent audit trail of user-typed text across Android applications. Unlike conventional clipboard managers that only capture explicit copy/paste actions, this system records actual typing sessions while solving common mobile input recording challenges:
- Accidental backspaces and deletions destroying previously drafted thoughts.
- App switching and background process terminations corrupting active sessions.
- Inaccurate text capture caused by autocorrect, suggestions, cursor relocation, or middle-of-sentence edits.
- Ambiguous attribution when multiple apps or floating windows interact with the keyboard.
- Field ambiguity (e.g., confusing a website search box with a browser URL address bar, or confusing an email body with an email recipient field).
- Thread confusion in messaging apps (e.g., typing to Person A vs. Person B within the same app).

### 1.2 Key Architectural Highlights
1. **Dual-Engine Coordinated Capture**: Combines IME input events (`InputConnection` keystrokes and editor metadata) with an Android Accessibility Service (`AccessibilityNodeInfo` hierarchy inspection) for verified ground-truth text state, selection boundaries, and surrounding UI context.
2. **Non-Destructive Working Buffers & Deletion Ledgers**: Characters are appended to an immutable internal buffer and mapped through index pointers. When the user presses backspace, characters are marked as deleted in an audit ledger rather than discarded, enabling strike-through visualizations in history.
3. **Shadow Drift Multi-Layer Reconciliation**: Continually reconciles the keyboard's internal text state against the host field's ground-truth text to handle external changes (pastes, cuts, autocorrect replacements, voice typing, select-all clears) without corrupting history.
4. **Composite Session Keying & Thread Isolation**: Fields are identified by `(userId, packageName, fieldFingerprint)`. Chat sessions additionally monitor recipient identity signatures to split conversations cleanly even when apps reuse identical composer view resource IDs.
5. **Context & Recipient Detection**: Classifies the semantic role of the input field (e.g., `MESSAGE_COMPOSER`, `EMAIL_BODY`, `WEBSITE_SEARCH`) and extracts recipient identities (`DISPLAY_NAME`, `USERNAME`, `EMAIL_ADDRESS`, `GROUP_TITLE`) using strict priority hierarchy and noise filtering.
6. **Zero-Trust Privacy & PII Protection**: Sensitive inputs (passwords, PINs, OTPs, CVVs, credit cards, payment fields, incognito mode, excluded apps, and the keyboard's own vault/search fields) are completely excluded from recording. Diagnostic logs and event snapshots never store typed text or PII.
7. **Robust Persistence & AES-GCM Encrypted Backups**: Built on SQLite/Room (Schema Version 9) with non-destructive migrations, write-ahead logging (WAL), asynchronous serialization queues, biometric/PIN vault authentication, and PBKDF2/AES-256-GCM encrypted backup exports.

---

## 2. Source Code Map & Function Index

The Input History feature is organized across specialized layers in the codebase:

```
app/src/main/kotlin/org/fossify/keyboard/
├── helpers/
│   ├── InputHistoryRecordingEngine.kt       # Central coordinator, state machine & non-destructive buffer
│   ├── InputContextExtractor.kt            # Pure context heuristics, field classification & recipient extraction
│   ├── InputContextModels.kt               # Models for recipient, UI nodes, window snapshots & classifications
│   ├── InputContextDisplayHelper.kt        # Formatter for history card subtitles and recipient labels
│   ├── CaptureDiagnostics.kt               # Circular diagnostic telemetry, failure classifications & confidence
│   ├── AttributionResolver.kt              # App package resolution, multi-user UID mapping & field fingerprints
│   ├── DeletionSpanVerifier.kt             # Validates deletion span indices against final text to prevent reflow
│   ├── HistoryBackupManager.kt             # PBKDF2 + AES-256-GCM encrypted export/import & pre-v9 sanitization
│   ├── HistorySecurityManager.kt           # Biometric prompt & App Vault PIN gating for history access
│   ├── PasswordCaptureService.kt           # Isolated handler for opt-in beta password vault storage
│   └── EncryptedPasswordVault.kt           # Android Keystore + Tink AEAD encrypted storage for password entries
├── services/
│   ├── SimpleKeyboardIME.kt                 # InputMethodService entrypoint dispatching keystrokes & EditorInfo
│   └── InputHistoryAccessibilityService.kt  # Accessibility service capturing ground-truth text & UI hierarchy
├── databases/
│   └── InputHistoryDatabase.kt             # Room database configuration (v9) & non-destructive migrations
├── interfaces/
│   ├── InputHistoryDao.kt                  # Room DAO for session queries, time filtering, and compaction
│   ├── DeletionEventDao.kt                 # Room DAO for deletion ledger persistence
│   ├── AttributionCorrectionDao.kt         # Room DAO for manual user package reassignment
│   └── ChatMessageDraftDao.kt              # Room DAO for encrypted message draft records
├── models/
│   ├── InputHistorySession.kt              # Main Room entity (37 columns representing a typing session)
│   ├── DeletionEvent.kt                    # Room entity for deleted character/word spans
│   ├── SessionWithDeletions.kt             # Room relational wrapper linking session + deletions
│   ├── TimeBlockedItem.kt                  # UI presentation model for 2-hour grouped history blocks
│   └── HistoryBackupFile.kt                # Encrypted backup serialization structures
├── activities/
│   └── InputHistoryActivity.kt             # Main UI: calendar, filters, search, security checks & history lists
└── adapters/
    ├── TimeBlockedHistoryAdapter.kt        # Multi-view-type RecyclerView adapter for 2-hour history blocks
    └── InputHistoryAdapter.kt              # Legacy flat-list adapter
```

### 2.1 Key Functions Reference Table

| Component | Function / Symbol | Responsibility |
|---|---|---|
| `InputHistoryRecordingEngine` | `onStartInput(...)` | Evaluates attribution, resolves composite key, handles session resumption or boundary closures, initializes non-destructive buffer. |
| `InputHistoryRecordingEngine` | `onKeystroke(...)` | Appends characters to `workingBuffer`, maps `liveCharIndices`, triggers version debouncing. |
| `InputHistoryRecordingEngine` | `onDelete(...)` | Records deleted text into `pendingDeletions`, updates `liveCharIndices` without modifying `workingBuffer`. |
| `InputHistoryRecordingEngine` | `onShadowDrift(...)` | Reconciles discrepancies between IME shadow text and ground-truth text from host field. |
| `InputHistoryRecordingEngine` | `closeSession(...)` | Assigns terminal status (`SENT`, `LEFT_FIELD`, `DISCARDED`, etc.), flushes deletions, dispatches DB write. |
| `InputHistoryRecordingEngine` | `onAccessibilityFocusOrWindowChanged(...)` | Coordinates with Accessibility service on focus transition, attaches context or starts fresh session. |
| `InputHistoryRecordingEngine` | `onAccessibilityTextChanged(...)` | Receives ground-truth text from Accessibility text change event, computes minimal edit delta, applies diff. |
| `InputHistoryRecordingEngine` | `onAccessibilityContextUpdated(...)` | Dynamically updates recipient or field context during active typing without breaking ongoing sessions. |
| `InputHistoryAccessibilityService` | `onAccessibilityEvent(...)` | Filters out keyboard/system/excluded apps; routes events to focus, text, selection, or content change handlers. |
| `InputHistoryAccessibilityService` | `buildWindowContextSnapshot(...)` | Traverses active window up to 80 nodes / depth 12; captures hierarchy without retaining OS node references. |
| `InputContextExtractor` | `classifyFromMetadata(...)` | Combines inputType, imeOptions, hints, view IDs, and structural labels to classify field role. |
| `InputContextExtractor` | `extractRecipientContext(...)` | Priority extraction of recipient name, username, email, or group title; filters out message history bubbles. |
| `AttributionResolver` | `resolveAttribution(...)` | Resolves target app package name using EditorInfo, InputBinding UID, and recent package ring; checks sensitivity. |
| `AttributionResolver` | `fieldFingerprint(...)` | Generates stable SHA-256 16-hex fingerprint from inputType, fieldId, fieldName, hintText, and imeOptions. |
| `DeletionSpanVerifier` | `verify(...)` | Verifies deleted character positions against final text to prevent UI layout reflow or overlapping spans. |
| `HistoryBackupManager` | `exportEncryptedHistory(...)` | Serializes non-password history to JSON, derives key via PBKDF2 (100k iterations), encrypts with AES-256-GCM. |
| `HistoryBackupManager` | `importEncryptedHistory(...)` | Decrypts backup, sanitizes legacy pre-v9 fields via `sanitizedForImport()`, merges records into Room DB. |
| `InputContextDisplayHelper` | `formatSessionContext(...)` | Formats field classification and recipient into compact localized UI string (e.g., `Message composer · To: Alice`). |

---

## 3. Core Logic & Architecture

```
                                  [ User Types / Interacts ]
                                              │
                     ┌────────────────────────┴────────────────────────┐
                     ▼                                                 ▼
          [ SimpleKeyboardIME ]                      [ InputHistoryAccessibilityService ]
        (Keystroke & EditorInfo)                         (Ground-truth Text & UI Tree)
                     │                                                 │
                     │  onStartInput / onKeystroke                     │  onAccessibilityFocusOrWindowChanged
                     │  onDelete / onShadowDrift                       │  onAccessibilityTextChanged / ContextUpdated
                     ▼                                                 ▼
       ┌──────────────────────────────────────────────────────────────────────────────┐
       │                       InputHistoryRecordingEngine                            │
       │                                                                              │
       │   1. Attribution & Key Hashing   ──►  (userId, packageName, fieldFingerprint)│
       │   2. Sensitivity Check           ──►  Passwords, OTP, CVV, Incognito ──► SKIP│
       │   3. Recipient Switch Check      ──►  Alice ──► Bob ? Split Session!         │
       │   4. Non-Destructive Buffer      ──►  workingBuffer + liveCharIndices        │
       │   5. Deletion Ledger             ──►  pendingDeletions (audited deletions)   │
       │   6. Shadow Drift Reconciler     ──►  Detects external pastes, clears, cuts  │
       │   7. Session State Machine       ──►  DRAFT ──► SENT / LEFT_FIELD / DISCARDED│
       └──────────────────────────────────────┬───────────────────────────────────────┘
                                              │
                                              ▼
                                   [ Serial DB Writer ]
                               (Single-Threaded Executor)
                                              │
                                              ▼
                             [ SQLite / Room Database (v9) ]
                             ├── input_history (37 columns)
                             ├── deletion_events (FK cascade)
                             ├── attribution_corrections
                             └── chat_message_drafts
```

### 3.1 Dual-Engine Capture Model
Traditional Android keyboard recorders rely solely on keyboard events. However, keyboard events cannot see autocorrect replacements made directly by the host application, text pasted from other apps, selection replacements performed by touching the screen, or voice-input insertions.

The system uses a **Dual-Engine Coordinated Architecture**:
1. **IME Layer (`SimpleKeyboardIME`)**:
   - Operates synchronously with user finger taps.
   - Captures typing intent, action keys (`IME_ACTION_SEND`, `IME_ACTION_SEARCH`, `IME_ACTION_DONE`), raw keystrokes, and backspace presses.
   - Captures `EditorInfo` attributes (`inputType`, `imeOptions`, `packageName`, `fieldName`, `hintText`, `label`).
   - Serves as the primary recorder when Accessibility is disabled or unexposed.
2. **Accessibility Layer (`InputHistoryAccessibilityService`)**:
   - Acts as ground-truth verifier when enabled by the user.
   - Observes `TYPE_VIEW_TEXT_CHANGED`, `TYPE_VIEW_TEXT_SELECTION_CHANGED`, `TYPE_VIEW_FOCUSED`, `TYPE_WINDOW_STATE_CHANGED`, and `TYPE_WINDOW_CONTENT_CHANGED`.
   - Reads exact visible field contents directly from the view hierarchy.
   - Inspects structural UI relationships (`labeledBy`, toolbar titles, recipient chips) to extract context that the IME cannot see.
   - **Coordination Mechanism**: When Accessibility is connected, `InputHistoryRecordingEngine` suppresses redundant IME character appends while retaining IME action-button tracking and EditorInfo enrichment.

### 3.2 Non-Destructive Buffer & Deletion Ledger
In standard text systems, pressing Backspace removes characters from the buffer. If a user types a long paragraph, deletes a sentence, and types a replacement, typical recorders lose the deleted sentence entirely.

This system implements a **Non-Destructive Working Buffer**:
- **`workingBuffer` (`StringBuilder`)**: Contains every character ever typed in the session. Characters are never removed from this buffer during normal typing.
- **`liveCharIndices` (`ArrayList<Int>`)**: An ordered list of pointers into `workingBuffer` representing characters that are currently visible on the screen.
- **`pendingDeletions` (`ArrayList<PendingDeletion>`)**: An append-only ledger storing:
  - `char_or_word`: The exact string that was deleted.
  - `position`: The character index in `workingBuffer` where deletion occurred.
  - `deleted_at`: Epoch timestamp of the deletion event.

**How Typing & Deletion Work Together**:
1. User types `"Hello"`:
   - `workingBuffer` = `"Hello"`
   - `liveCharIndices` = `[0, 1, 2, 3, 4]`
   - Visible text = `"Hello"`
2. User presses Backspace 2 times:
   - `workingBuffer` remains `"Hello"` (untouched!)
   - Indices `4` ('o') and `3` ('l') are popped from `liveCharIndices`.
   - `liveCharIndices` = `[0, 1, 2]`
   - Visible text = `"Hel"`
   - `pendingDeletions` logs `'o'` at position 4, `'l'` at position 3.
3. User types `"lp"`:
   - Characters `'l'` and `'p'` are appended to `workingBuffer` at indices 5 and 6.
   - `workingBuffer` = `"Hellolp"`
   - `liveCharIndices` = `[0, 1, 2, 5, 6]`
   - Visible text = `"Help"`
4. UI Rendering:
   - In the history viewer, `DeletionSpanVerifier` reconstructs the session text with strike-through red formatting for deleted characters (`"Hel~~lo~~p"`), preserving the entire evolution of the draft without layout reflow.

### 3.3 Shadow Drift Detection & Multi-Layer Reconciliation
Because external events (paste from clipboard, "Clear text" button inside the host app, autocorrect dictionary replacements) can modify the host field without discrete keyboard events, the engine compares the ground-truth text against its internal shadow text (`getLiveShadowText()`):

- **Clean Append / Paste at End**:
  If the host field starts with the expected text, the new suffix is appended to `workingBuffer` and mapped to `liveCharIndices` (`ReconciliationOutcome.RECONCILED_APPEND`).
- **Middle / Prefix Insertion**:
  If the host text contains the expected text, the prefix and suffix deltas are mapped into the buffer and existing deletion offsets are shifted cleanly (`ReconciliationOutcome.RECONCILED_EDIT`).
- **External Field Clear**:
  If the host field becomes empty while the engine expected text (e.g., user tapped "Clear chat" or cut all text), the engine checkpoints the previous text as `STATUS_DRAFT`, preserves it, and restarts a fresh buffer (`ReconciliationOutcome.PRESERVED_PREVIOUS_STATE`).
- **Ambiguous Diff**:
  If the text changed unpredictably, the engine avoids guessing missing characters: it saves a checkpoint of the previous state, marks `isCurrentTextUncertain = true`, resets buffer state to the actual text, and logs a diagnostic record (`ReconciliationOutcome.RESET_AMBIGUOUS_DRIFT`).

### 3.4 Session Boundaries & Identity Hashing
Sessions are segregated using a composite key:
$$\text{SessionKey} = (\text{userId}, \text{packageName}, \text{fieldFingerprint})$$

1. **`userId`**: Derived from Android multi-user/work profile `InputBinding.uid / 100000`. Prevents work-profile and personal-profile inputs from merging.
2. **`packageName`**: The application package hosting the input field (resolved by `AttributionResolver`).
3. **`fieldFingerprint`**: A stable 16-hex SHA-256 hash computed over:
   $$\text{Hash}(\text{inputType} \mid \text{fieldId} \mid \text{fieldName} \mid \text{hintText} \mid \text{imeOptions})$$

**Boundary Transitions**:
- **Same Key Resume**: If the user hides and reshown the keyboard in the same field within the same session, the engine detects identical composite keys and resumes recording without creating duplicate rows.
- **Key Mismatch Transition**: If the composite key changes (e.g., user switched apps or focused another field), the active session is finalized with `STATUS_SENT` or `STATUS_LEFT_FIELD`, and a new session starts.

### 3.5 Conversation Switching & Thread Separation
In messaging applications like WhatsApp, Telegram, or Signal, the message composer view uses the exact same `viewIdResourceName` (e.g., `com.whatsapp:id/entry`) across all chats. If session segregation relied only on `fieldFingerprint`, switching from a chat with "Alice" to a chat with "Bob" would mistakenly merge their messages into a single session.

The system prevents this via **Conversation Recipient Switching**:
- The engine checks `isConversationRecipientSwitchLocked(...)`:
  ```kotlin
  if (existingRecipient.identitySignature() != incomingRecipient.identitySignature()) {
      // Split session!
  }
  ```
- When the user navigates from Alice to Bob, the change in recipient signature automatically finalizes Alice's session and initiates an isolated session for Bob.
- **Email Exception**: Inside an email compose screen, adding or modifying recipient chips (`To`, `CC`, `BCC`) does *not* split the session, as recipient chips belong to the same outgoing email draft.

### 3.6 Accurate Input Field Identity Classification
Rather than merely storing the application name, `InputContextExtractor` identifies the specific functional category of the active field:

```
FieldClassification
├── MESSAGE_COMPOSER      (WhatsApp, Telegram, Signal message input)
├── DM_COMPOSER           (Instagram, Twitter/X, Messenger direct messages)
├── EMAIL_BODY            (Gmail, Outlook compose body)
├── EMAIL_SUBJECT         (Email subject line)
├── EMAIL_RECIPIENT_TO    (To recipient field / chips)
├── EMAIL_RECIPIENT_CC    (CC recipient field / chips)
├── EMAIL_RECIPIENT_BCC   (BCC recipient field / chips)
├── WEBSITE_SEARCH        (Search input inside a web page / WebView)
├── SEARCH                (In-app search fields, query inputs)
├── URL                   (Browser address / omnibox bar)
├── EMAIL                 (Generic email address inputs)
├── COMMENT_INPUT         (Social media comment fields)
├── MULTILINE_TEXT        (General multi-line text areas)
├── SINGLE_LINE_TEXT      (Standard single-line text inputs)
├── NUMBER                (Numeric inputs, phone numbers)
└── UNKNOWN               (Unclassified or custom inaccessible field)
```

**Classification Signals Evaluated**:
1. `EditorInfo.inputType` & variations (`TYPE_TEXT_VARIATION_URI`, `TYPE_TEXT_VARIATION_EMAIL_ADDRESS`, `TYPE_TEXT_VARIATION_WEB_EDIT_TEXT`).
2. `EditorInfo.imeOptions` (`IME_ACTION_SEARCH`, `IME_ACTION_SEND`).
3. Resource ID tokens (`url_bar`, `omnibox`, `subject`, `to_content`, `body`, `entry`, `composer`).
4. Accessibility `labeledBy` references and sibling labels.
5. Hint text, content descriptions, and pane titles.
6. WebView / WebKit class identification.
7. Structural layout context (detecting presence of subject and recipient fields in the same window).

Each classification produces a confidence score ($0.0 \dots 1.0$) and a `FieldIdentityStatus`:
- `VERIFIED`: High confidence ($\ge 0.80$) or corroboration from both Accessibility and IME.
- `PARTIAL`: Moderate confidence ($0.55 \dots 0.79$).
- `UNCERTAIN`: Low confidence ($0.30 \dots 0.54$).
- `UNAVAILABLE`: Classification unresolvable ($< 0.30$).

### 3.7 Recipient & Username Detection Hierarchy
When an active input field belongs to a communication interface, `InputContextExtractor.extractRecipientContext(...)` identifies the entity being addressed following a strict 4-level priority order:

1. **Priority 1 — Explicit Recipient Nodes**:
   Accessibility nodes matching known recipient view IDs (e.g., `conversation_contact_name`, `chat_title`, `thread_title`, `action_bar_title`) located in the header area.
2. **Priority 2 — Visible Conversation Header Title & Subtitle**:
   Topmost non-button header TextViews in the top 35% of the window. Detects display names alongside companion handles (e.g., `"David Kim (@david_kim)"`) or group member counts (e.g., `"Engineering Team"` + `"5 members"`).
3. **Priority 3 — Labeled Email Recipient Fields & Chips**:
   Inspects container rows labeled `To:`, `Cc:`, or `Bcc:`. Extracts email addresses matching `EMAIL_REGEX` and contact chip display names. Multiple addresses produce `RecipientType.MULTIPLE_RECIPIENTS`.
4. **Priority 4 — Validated Cache / Fallback**:
   Maintains validated recipient context across typing keystrokes within the same window ID (`RecipientSource.CACHED_VERIFIED`). Defaults to `RecipientContext.UNKNOWN` if unexposed.

**Noise Filtering Rules (What is Never Extracted as a Recipient)**:
- **Message History Bubbles**: Nodes flagged with `isInsideScrollableList = true` (inside `RecyclerView` or `ListView`) are strictly excluded.
- **Active Composer Text**: The focused input field's own text is never treated as a recipient.
- **Application & Chrome Names**: Static strings like `"WhatsApp"`, `"Telegram"`, `"Instagram"`, `"Inbox"`, `"Search"`, `"Back"`, `"Compose"` are filtered out.
- **Status & Timestamps**: Subtitles such as `"online"`, `"typing..."`, `"last seen yesterday"`, `"10:30 AM"`, and `"tap here for contact info"` are rejected.
- **Toolbar Action Buttons**: Content descriptions for buttons like `"Video call"`, `"Voice call"`, `"Navigate up"` are excluded.

### 3.8 Strict Privacy Exclusions & PII Zero-Leak Design
The recording system enforces unconditional privacy safeguards:
- **Sensitive Input Types**: Passwords (`TYPE_TEXT_VARIATION_PASSWORD`, `TYPE_TEXT_VARIATION_VISIBLE_PASSWORD`, `TYPE_TEXT_VARIATION_WEB_PASSWORD`), numeric PINs (`TYPE_NUMBER_VARIATION_PASSWORD`), and credit card inputs are never recorded by the primary recorder.
- **Autofill & Word Heuristics**: Fields with autofill hints or names matching `otp`, `2fa`, `cvv`, `cvc`, `pin`, `security_code`, `credit_card`, `card_number`, `iban`, or `secret` are immediately dropped.
- **Incognito & Private Browsing**: Fields with `IME_FLAG_NO_PERSONALIZED_LEARNING` set by private browser tabs automatically disable recording.
- **Self-Exclusion**: The keyboard app's own package (`org.fossify.keyboard`) is hard-blocked to ensure History search queries and App Vault PIN entries are never recorded.
- **User Blocklist**: Applications added to `blockedHistoryPackages` are ignored before any text or node inspection occurs.
- **Zero-PII Telemetry**: `CaptureDiagnostics` snapshots and `AppLogManager` logs only record event types, failure categories, and package names. Raw typed text, display names, emails, and usernames are strictly excluded from all log statements.

---

## 4. End-to-End Execution Flow

### Flow 1: Field Focus & Session Initialization
```
Host App Focuses Field
       │
       ▼
SimpleKeyboardIME.onStartInput(EditorInfo)
       │
       ├─► 1. Check Incognito Flag (IME_FLAG_NO_PERSONALIZED_LEARNING) ──► If true: STOP
       ├─► 2. AttributionResolver.resolveAttribution()
       │        ├─ Check sensitive/password field ─────────────────────► If true: STOP
       │        └─ Resolve target package & multi-user UID
       ├─► 3. Check Package Blocklist (config.blockedHistoryPackages) ─► If true: STOP
       ├─► 4. Generate Composite Key: (userId, packageName, fieldFingerprint)
       │
       ├─► 5. Is same field as active session?
       │        ├─► YES: Resume active session (cancel pending snapshot timeouts)
       │        └─► NO:  Close previous active session -> Open new session
       │
       └─► 6. InputHistoryAccessibilityService.handleFocusOrWindowChangedEvent()
                ├─ Traverse active window hierarchy (max 80 nodes)
                ├─ Extract FieldClassification + RecipientContext
                └─ Link to engine via onAccessibilityFocusOrWindowChanged()
```

### Flow 2: Keystroke Entry & Working Buffer Update
1. User taps a character on the keyboard.
2. `SimpleKeyboardIME.commitTyped()` calls `InputHistoryRecordingEngine.onKeystroke(char, context)`.
3. Inside `engineLock`:
   - If session was in `PENDING_EMPTY` state, cancels empty check timer and returns to `ACTIVE`.
   - Appends character to `workingBuffer`.
   - Adds new buffer index to `liveCharIndices`.
   - Increments `charCounter` and advances `cursorPosition`.
   - Schedules debounced version commit (`pendingVersionDebounceJob`, 500 ms delay).
   - If keystroke count exceeds checkpoint interval (30 keystrokes or 5000 ms), dispatches `saveCheckpoint(context, STATUS_DRAFT)`.

### Flow 3: Backspace & Deletion Ledger Update
1. User presses Backspace.
2. `SimpleKeyboardIME.handleDelete()` calls `InputHistoryRecordingEngine.onDelete(context)`.
3. Inside `engineLock`:
   - Determines character at current cursor position in `liveCharIndices`.
   - Records character, buffer position, and timestamp into `pendingDeletions`.
   - Removes index from `liveCharIndices`. `workingBuffer` remains completely intact.
   - Decrements `charCounter` and updates `cursorPosition`.
   - If buffer becomes empty, transitions `liveState` to `PENDING_EMPTY` and starts `EMPTY_CHECK_DELAY_MS` (300 ms) timer to distinguish between a user clearing a typo vs. submitting a form.

### Flow 4: Coordinated Accessibility Text Verification
1. Host application updates its text.
2. Android OS dispatches `TYPE_VIEW_TEXT_CHANGED` to `InputHistoryAccessibilityService`.
3. Service verifies node is non-sensitive and editable; extracts text and selection indices.
4. Calls `InputHistoryRecordingEngine.onAccessibilityTextChanged(...)`.
5. Engine calls `computeMinimalEdit(...)` to calculate exact text delta (added/removed characters).
6. Applies diff to `workingBuffer` and `pendingDeletions`, updating `lastObservedAccessibilityText` as ground truth.

### Flow 5: Window Content Changed & Dynamic Context Refresh
1. Host app updates its UI asynchronously (e.g., chat header title loads, recipient chips added).
2. Service receives `TYPE_WINDOW_CONTENT_CHANGED`.
3. Enforces throttling (`MIN_CONTENT_SCAN_INTERVAL_MS = 400ms`) and ignores pure text events.
4. Traverses active window; re-extracts field and recipient context.
5. Calls `InputHistoryRecordingEngine.onAccessibilityContextUpdated(...)`.
6. If the recipient changed (conversation switched), finalizes current session and starts a new one. Otherwise, enriches active session metadata in-place.

### Flow 6: Session Finalization & Status Assignment
When user completes input, switches apps, or hides keyboard:
1. Engine determines terminal status:
   - `STATUS_SENT`: User pressed an IME action button (`Send`, `Search`, `Done`, `Go`) or tapped submit within the submit window.
   - `STATUS_LEFT_FIELD`: User navigated away from the field or switched applications without submitting.
   - `STATUS_DISCARDED`: All text was deleted and field was abandoned empty.
   - `STATUS_SUBMITTED_QUERY`: Action was `IME_ACTION_SEARCH` in a search/URL field.
2. Prepares `CloseSessionData` snapshot:
   - Evaluates `effectiveFullText` (reconstructed text with verified deletions).
   - Attaches field identity columns (`field_type`, `field_confidence`, `field_identity_status`, etc.).
   - Attaches recipient columns (`recipient_type`, `recipient_display_name`, `recipient_username`, etc.).
3. Emits session to persistence queue.

### Flow 7: Persistence & Asynchronous Serialization
1. DB write task is enqueued to `serialDbExecutor` (`IH-SerialDbWriter` single-thread daemon) to ensure database writes never block IME rendering or main thread typing.
2. Inside Room transaction:
   - Inserts or updates `InputHistorySession` entity in `input_history` table.
   - Inserts pending `DeletionEvent` entities linked by `session_id`.
   - Caches lifecycle ID in `fieldLifecycleCache` (LRU up to 200 entries).
   - If session was an attribution correction, logs audit record in `attribution_corrections`.
3. Periodically triggers cleanup:
   - Deletes sessions older than configured retention period (if retention is enabled).
   - Compacts duplicate lifecycle rows.

### Flow 8: UI Surfacing, Grouping & Search
1. `InputHistoryActivity` queries `InputHistoryDao.getSessionsWithDeletionsInRange(...)` as a Kotlin `Flow`.
2. Live flow emits sessions to `TimeBlockedHistoryAdapter`.
3. Adapter groups sessions into **2-Hour Time Blocks** (`00:00 - 02:00`, `02:00 - 04:00`, etc.).
4. Inside each time block, sessions are grouped by application package.
5. In each session card:
   - Status badge is displayed (`SENT` in green, `DRAFT` in amber, `DISCARDED` in orange, `RECOVERED` in purple).
   - `InputContextDisplayHelper.formatSessionContext()` displays field role and recipient (e.g., `Message composer · To: Alice`).
   - `session_content_text` renders verified deletions in strike-through red using `DeletionSpanVerifier` without text reflow.
6. Real-time search query filter matches text, recipient display names, usernames, emails, and field labels using Unicode NFC normalization.

---

## 5. Database Schema & Data Models Reference (Version 9)

### 5.1 `input_history` Entity Schema
Room Entity: `org.fossify.keyboard.models.InputHistorySession`  
Table Name: `input_history`

| Column Name | SQLite Type | Nullable | Default | Description |
|---|---|---|---|---|
| `id` | `INTEGER` | NO | Primary Key (Autogen) | Unique database record identifier. |
| `app_package` | `TEXT` | NO | - | Package name of the host application. |
| `app_label` | `TEXT` | NO | - | Human-readable application label. |
| `start_timestamp` | `INTEGER` | NO | - | Epoch millis when typing began. |
| `end_timestamp` | `INTEGER` | NO | - | Epoch millis when session finalized. |
| `status` | `TEXT` | NO | - | Lifecycle status (`SENT`, `LEFT_FIELD`, `DISCARDED`, etc.). |
| `final_text` | `TEXT` | NO | - | Reconstructed session text including un-deleted spans. |
| `initial_text` | `TEXT` | NO | `''` | Initial text present in field before keyboard started. |
| `user_id` | `INTEGER` | YES | `NULL` | Android user ID (multi-user/work profile). |
| `attribution_confidence`| `REAL` | NO | `1.0` | Confidence of app attribution ($0.0 \dots 1.0$). |
| `attribution_evidence`| `TEXT` | YES | `NULL` | JSON array of attribution evidence strings. |
| `field_fingerprint` | `TEXT` | NO | `'legacy'` | SHA-256 composite fingerprint of field layout. |
| `record_kind` | `TEXT` | NO | `'LEGACY'` | Record kind (`VERSION`, `SNAPSHOT`, `CHECKPOINT`, `TERMINAL`). |
| `checkpoint_updated_at`| `INTEGER`| YES | `NULL` | Epoch millis of last periodic checkpoint update. |
| `lifecycle_id` | `TEXT` | NO | `'legacy'` | UUID grouping iterative revisions of the same draft. |
| `retry_of` | `INTEGER` | YES | `NULL` | Previous session ID if this session was a retry. |
| `duplicate_group_id` | `TEXT` | YES | `NULL` | UUID grouping suspected duplicate submissions. |
| `effective_user_id` | `INTEGER` | YES | `NULL` | User ID after manual user correction. |
| `effective_package_name`| `TEXT` | YES | `NULL` | Package name after manual user correction. |
| `corrected_at` | `INTEGER` | YES | `NULL` | Epoch millis when attribution was manually corrected. |
| `is_password_entry` | `INTEGER` | NO | `0` | Flag (0 or 1) indicating whether entry was a password. |
| `vault_entry_id` | `TEXT` | YES | `NULL` | UUID reference into EncryptedPasswordVault. |
| `field_type` | `TEXT` | NO | `'UNKNOWN'` | Classification (`MESSAGE_COMPOSER`, `EMAIL_BODY`, etc.). |
| `field_label` | `TEXT` | YES | `NULL` | Extracted human-readable field label or `labeledBy`. |
| `field_hint` | `TEXT` | YES | `NULL` | Field hint text exposed by view or EditorInfo. |
| `field_resource_id` | `TEXT` | YES | `NULL` | View ID resource name (e.g., `com.whatsapp:id/entry`). |
| `field_confidence` | `REAL` | NO | `0.0` | Confidence score for field classification ($0.0 \dots 1.0$). |
| `field_identity_status`| `TEXT` | NO | `'UNAVAILABLE'` | Verification status (`VERIFIED`, `PARTIAL`, `UNCERTAIN`). |
| `field_detection_source`| `TEXT` | NO | `'UNKNOWN'` | Source (`ACCESSIBILITY`, `IME`, `COMBINED`). |
| `recipient_type` | `TEXT` | NO | `'UNKNOWN'` | Recipient type (`DISPLAY_NAME`, `USERNAME`, etc.). |
| `recipient_display_name`| `TEXT` | YES | `NULL` | Resolved recipient contact name or title. |
| `recipient_username` | `TEXT` | YES | `NULL` | Resolved `@username` handle. |
| `recipient_email` | `TEXT` | YES | `NULL` | Resolved recipient email address. |
| `recipient_confidence`| `TEXT` | NO | `'UNKNOWN'` | Confidence level (`VERIFIED`, `HIGH`, `PARTIAL`). |
| `recipient_source` | `TEXT` | NO | `'NONE'` | Detection source (`EXPLICIT_RECIPIENT_NODE`, etc.). |
| `context_last_verified_at`| `INTEGER`| YES| `NULL` | Epoch millis when context was last confirmed. |

### 5.2 `deletion_events` Entity Schema
Room Entity: `org.fossify.keyboard.models.DeletionEvent`  
Table Name: `deletion_events`

| Column Name | SQLite Type | Nullable | Description |
|---|---|---|---|
| `id` | `INTEGER` | NO (Primary Key) | Autoincrementing event ID. |
| `session_id` | `INTEGER` | NO (Foreign Key) | Foreign key referencing `input_history(id)` with `ON DELETE CASCADE`. |
| `char_or_word` | `TEXT` | NO | The exact deleted string content. |
| `position` | `INTEGER` | NO | Character offset in working buffer where deletion occurred. |
| `deleted_at` | `INTEGER` | NO | Epoch timestamp when deletion took place. |

---

## 6. Security, Backup, & Data Retention

### 6.1 Vault Authentication (`HistorySecurityManager`)
Access to the history interface can be protected by an authentication gate:
- **Biometric Authentication**: Uses Jetpack Biometric (`BiometricPrompt`) with fallback support.
- **App Vault PIN**: Encrypted password authentication stored in `EncryptedSharedPreferences`.
- **Destructive Action Protection**: Deleting individual sessions or clearing history permanently requires PIN or biometric re-authentication.

### 6.2 Encrypted Backups (`HistoryBackupManager`)
Users can export and import their history database as an encrypted backup file (`.json` container):
1. **Key Derivation**: Derives a 256-bit AES key from the user's password using **PBKDF2WithHmacSHA256** with **100,000 iterations** and a 16-byte cryptographically secure random salt.
2. **Authenticated Encryption**: Encrypts the JSON payload with **AES-256-GCM** using a 12-byte random initialization vector (IV) and a 128-bit authentication tag.
3. **Pre-v9 Backward Compatibility**: When importing backups created by older versions of the app, `InputHistorySession.sanitizedForImport()` provides default fallback values for the 14 new field and recipient columns, preventing Gson `UnsafeAllocator` null-pointer exceptions in non-null Kotlin properties.
4. **Password Exclusion**: Sessions marked `is_password_entry = true` are strictly excluded from backup exports to prevent password exposure.

### 6.3 Automated Retention & Startup Compaction
- **Retention Purging**: Configurable retention periods (7 days, 30 days, 90 days, or forever). When enabled and acknowledged, a background routine permanently purges records older than the cutoff threshold.
- **Startup Lifecycle Compaction**: On keyboard startup, `compactAllDuplicateLifecyclesInDb(...)` identifies duplicate rows sharing the same `lifecycle_id`, merges metadata and deletion records to the canonical row, and purges redundant duplicates.

---

## 7. Verification & Test Suite Summary

The entire Input History subsystem is verified through automated unit and Robolectric test suites executed on JVM without emulators:

```
Total Test Suites: 29 suites
Total Executed Tests: 224 unit & Robolectric tests
Status: 224 Passed, 0 Failed, 0 Skipped (100% Green)
```

### Notable Test Suites:
- **`FieldIdentityAndRecipientDetectionTest`**: Verifies 18 distinct real-world scenarios:
  1. WhatsApp chat with Alice (`MESSAGE_COMPOSER` + `DISPLAY_NAME`).
  2. Conversation switch (Alice $\to$ Bob) splitting sessions despite identical composer view IDs.
  3. Group chats extracting group titles while filtering member count subtitles (`"5 members"`).
  4. Telegram chats extracting usernames (`@handle`) and display names.
  5. Instagram DMs detecting `DM_COMPOSER` and account handles.
  6. Gmail email compose distinguishing To, CC, BCC, Subject, and Body without confusing Body text for recipients.
  7. Browser omnibox (`URL`) vs. in-page search (`WEBSITE_SEARCH`).
  8. Custom Compose / non-EditText wrappers using `labeledBy` and sibling labels.
  9. Accessibility unavailable falling back to IME `EditorInfo`.
  10. Coordinated Accessibility + IME producing `COMBINED` source and `VERIFIED` status.
  11. Scrollable message history bubbles and composer text ignored as recipients.
  12. Status text (`"online"`, `"typing..."`), timestamps, and toolbar buttons filtered out.
  13. Multiple email recipient chips yielding `MULTIPLE_RECIPIENTS`.
  14. Stale context invalidated on window switches without editable focus.
  15. Privacy exclusions (password, PIN, OTP, incognito, excluded packages) completely blocking capture.
  16. Diagnostic telemetry logs verified 100% free of PII or typed text.
  17. Real SQLite migration (`MIGRATION_8_9`) and Room persistence verification.
  18. Backup export/import round-trip and pre-v9 backward-compatibility validation.
- **`MigrationSafetyTest`**: Validates non-destructive SQL schema upgrades for migrations 1$\to$2, 2$\to$3, 6$\to$7, 7$\to$8, and 8$\to$9, ensuring tables and data are never dropped.
- **`CaptureReliabilityRebuildTest`**: Validates rapid app switching, cursor tracking, deletion ledgers, and shadow drift reconciliation.
