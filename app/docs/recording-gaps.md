# Recording Gaps Analysis

This document records input paths that produce async or unexpected engine events during verification tests.

---

### **Gaps Summary Table**

| Test Name | Path Name | Expected vs Actual | Call-site (File:Line) |
| :--- | :--- | :--- | :--- |
| `testPath14_EnterOrIMEAction` | `onActionOrEnter` | **Expected**: Synchronous `onActionOrEnter` event record immediately upon invocation.<br>**Actual**: Delayed asynchronous execution via `pendingEmptyJob` coroutine (300ms delay for empty check), resulting in 0 events immediately when checked synchronously. | `app/src/main/kotlin/org/fossify/keyboard/services/SimpleKeyboardIME.kt:462` |

---

### **Detailed Gap Descriptions**

#### 1. `testPath14_EnterOrIMEAction`
- **Test Name**: `testPath14_EnterOrIMEAction`
- **Path Name**: `onActionOrEnter`
- **Call-Site**: `app/src/main/kotlin/org/fossify/keyboard/services/SimpleKeyboardIME.kt:462`
- **Expected Behavior**: Direct synchronous invocation of `onActionOrEnter` records an audit event immediately on the caller thread with path `"onActionOrEnter"`.
- **Actual Behavior**: When `emptyCheckDelayMs > 0`, `onActionOrEnter` schedules a background coroutine (`pendingEmptyJob`) with a 300ms delay before evaluating field status and closing the session. Immediate synchronous snapshot assertions fail unless test delay or dispatcher flushing is applied.
