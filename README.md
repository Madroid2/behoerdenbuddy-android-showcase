# BehördenBuddy — German Bureaucracy AI Assistant

> **An AI-powered Android app that helps people navigate German government bureaucracy — visas, tax, registration, insurance, and more.**
> Built as a complete production product: Android app + FastAPI backend + Claude AI + Google Play Billing.

[![Android](https://img.shields.io/badge/Android-Kotlin%20%7C%20Jetpack%20Compose-3DDC84?logo=android)](https://developer.android.com)
[![AI](https://img.shields.io/badge/AI-Claude%203.5%20Haiku%20(Anthropic)-6B4FBB?logo=anthropic)](https://anthropic.com)
[![Backend](https://img.shields.io/badge/Backend-FastAPI%20%7C%20Python%203.12-009688?logo=fastapi)](https://fastapi.tiangolo.com)
[![Billing](https://img.shields.io/badge/Billing-Google%20Play%20Billing%20v6-4285F4?logo=google-play)](https://developer.android.com/google/play/billing)

---

## What is it?

BehördenBuddy is a subscription AI assistant for anyone navigating German bureaucracy — expats, immigrants, and locals alike. Ask it anything about:

- 🏠 **Anmeldung / Abmeldung** (address registration)
- 💼 **Visa & Aufenthaltstitel** (residence permits, Blue Card, Chancenkarte)
- 💰 **Steuererklärung** (income tax, Finanzamt, Elster)
- 🏥 **Krankenversicherung** (GKV vs PKV, Krankenkasse selection)
- 👶 **Kindergeld / Elterngeld / Wohngeld** (family & housing benefits)
- 🚗 **Führerschein conversion**, Kfz-Zulassung
- 🏦 **Banking** (Girokonto, SCHUFA, expat account opening)

Responds in **German, English, Turkish, or Arabic** — whatever language the user writes in.

---

## Architecture

```
┌──────────────────────────────────────────────────────────────────┐
│                        Android App (Kotlin)                       │
│                                                                    │
│  ┌────────────────┐  ┌──────────────┐  ┌──────────────────────┐  │
│  │  UI Layer      │  │ Domain Layer │  │    Data Layer         │  │
│  │  Compose       │◄─│  Use Cases   │◄─│  Repositories        │  │
│  │  ChatViewModel │  │  SendMessage │  │  ChatRepositoryImpl  │  │
│  │  PaywallScreen │  │  CheckTrial  │  │  SubscriptionRepo    │  │
│  └────────────────┘  └──────────────┘  └──────────┬───────────┘  │
│                                                     │ HTTPS        │
│  ┌──────────────────┐  ┌───────────────────────┐   │              │
│  │  BillingManager  │  │  Room (chat history)  │   │              │
│  │  Play Billing v6 │  │  + DataStore prefs    │   │              │
│  └──────────────────┘  └───────────────────────┘   │              │
└────────────────────────────────────────────────────┼─────────────┘
                                                      │
┌────────────────────────────────────────────────────▼─────────────┐
│                    FastAPI Backend (Python 3.12)                   │
│                                                                    │
│  POST /v1/chat        — quota check → Claude → audit log          │
│  POST /v1/trial/check — device-fingerprint trial eligibility      │
│  POST /v1/session/tick — server-side session counter              │
│  POST /v1/validate-purchase — Google Play receipt verification    │
│                                                                    │
│  ┌──────────────────────┐   ┌─────────────────────────────────┐  │
│  │  Claude 3.5 Haiku    │   │  Session quota engine           │  │
│  │  (Anthropic API)     │   │  free: 3/month · trial: 10 total│  │
│  │  Structured system   │   │  pro: unlimited (Play verified) │  │
│  │  prompt, 10 rules    │   └─────────────────────────────────┘  │
│  └──────────────────────┘                                         │
│                                                                    │
│  Deployed on Fly.io · SQLite + SQLAlchemy ORM                     │
└───────────────────────────────────────────────────────────────────┘
```

---

## Key Engineering Decisions

### 1. Streaming AI Response in Compose UI

The chat screen renders Claude's response token-by-token as it streams in — identical to ChatGPT/Claude.ai. The `ChatViewModel` accumulates chunks and hot-updates a single message object in the list, avoiding full-list recomposition on every token.

```kotlin
// ChatViewModel.kt (excerpt)
is SendMessageResult.Success -> {
    var responseText = ""
    val assistantMessageId = UUID.randomUUID().toString()

    result.responseFlow.collect { chunk ->
        responseText += chunk
        val currentMessages = _uiState.value.messages.toMutableList()
        val existingIndex = currentMessages.indexOfFirst { it.id == assistantMessageId }
        val updatedMessage = ChatMessage(
            id = assistantMessageId,
            content = responseText,
            role = MessageRole.ASSISTANT,
            isStreaming = true   // drives animated cursor in UI
        )
        if (existingIndex >= 0) currentMessages[existingIndex] = updatedMessage
        else currentMessages.add(updatedMessage)

        _uiState.value = _uiState.value.copy(messages = currentMessages, isTyping = false)
    }
}
```

### 2. Tiered Session Quota — Client + Server

The business model has three tiers: **free** (3 sessions/month), **trial** (10 sessions total), and **pro** (unlimited). The quota is enforced on the server — the client cannot bypass it by modifying the APK.

```python
# backend/routers/chat.py (excerpt)
def _check_quota(device: Device) -> None:
    if device.tier == "pro":
        return  # Play-verified subscription → unlimited

    if device.tier == "trial":
        if device.trial_sessions_used >= settings.trial_total_session_cap:
            raise HTTPException(429, {"code": "trial_cap_reached", ...})
        return

    # FREE — rolling 30-day window, reset server-side
    if device.monthly_sessions_used >= settings.free_monthly_session_cap:
        raise HTTPException(429, {"code": "monthly_cap_reached", ...})
```

The Android `SendMessageUseCase` checks quota client-side first (avoids a network round-trip) and immediately navigates to the paywall if needed — server-side remains the authoritative gate.

### 3. Google Play Billing v6 — Monthly + Annual Subscriptions

Full Play Billing lifecycle: product query, purchase flow, acknowledgement, and restore. The `BillingManager` is a `@Singleton` that exposes a `StateFlow<List<Purchase>>` consumed by the subscription repository.

```kotlin
// BillingManager.kt (excerpt)
fun launchBillingFlow(activity: Activity, productId: String) {
    val productDetails = productDetailsMap[productId] ?: return
    val offerToken = productDetails.subscriptionOfferDetails?.firstOrNull()?.offerToken ?: return

    val params = BillingFlowParams.newBuilder()
        .setProductDetailsParamsList(listOf(
            BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(productDetails)
                .setOfferToken(offerToken)
                .build()
        ))
        .build()
    billingClient?.launchBillingFlow(activity, params)
}
```

### 4. WorkManager Deadline Notifications

Users set deadlines for bureaucratic tasks (e.g. "Anmeldung by 14 Nov"). A `@HiltWorker` fires a high-priority notification 24 hours before — scheduled precisely using `OneTimeWorkRequest` with a computed initial delay.

```kotlin
// DeadlineNotificationWorker.kt
@HiltWorker
class DeadlineNotificationWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        val title = inputData.getString(KEY_DEADLINE_TITLE) ?: return Result.failure()
        // builds notification with deep-link PendingIntent → Deadlines screen
        ...
        return Result.success()
    }
}
```

### 5. Document Attachment in Chat

Users can attach PDF / document files to a chat message (e.g. a Bescheid they received from the Finanzamt) and ask Claude to explain it. The URI is resolved client-side, the document name is prepended to the message content, and the session is sent normally.

```kotlin
fun onDocumentAttached(uri: Uri, name: String, sizeKb: Long = 0L) {
    _uiState.value = _uiState.value.copy(
        attachedDocument = AttachedDocument(uri = uri, name = name, sizeKb = sizeKb)
    )
}
```

### 6. Claude System Prompt Engineering

The system prompt has 10 explicit behavioural rules that keep Claude on-topic, accurate, and multilingual — critical for a legal/bureaucracy context where hallucinated deadlines or wrong form names cause real harm.

```python
# Key rules (excerpt from claude_service.py)
# 2. Be precise — always state exact deadlines, form names (e.g. KG1, Anlage N), fees, office names
# 8. Do NOT make up laws, deadlines, or figures. When in doubt, give safest answer and note variance by Bundesland
# 7. Respond in same language as user — German, English, Turkish, Arabic supported
# 9. Keep answers concise but complete — 200-500 words unless more is genuinely needed
```

---

## Feature Set

| Feature | Status |
|---|---|
| AI chat powered by Claude 3.5 Haiku | ✅ |
| Streaming token-by-token response rendering | ✅ |
| Persistent chat history (Room DB) | ✅ |
| Document attachment (PDF/file → chat) | ✅ |
| Free / Trial / Pro subscription tiers | ✅ |
| Google Play Billing v6 (monthly + annual) | ✅ |
| Server-side session quota with rolling 30-day reset | ✅ |
| Purchase restore flow | ✅ |
| Deadline tracker with WorkManager notifications | ✅ |
| Multi-language: DE / EN / TR / AR | ✅ (Claude auto-detects) |
| Firebase Crashlytics + Analytics | ✅ |
| AdMob banner (free tier) | ✅ |
| German holiday calendar awareness | ✅ |
| Demo mode (offline, no API calls) | ✅ |
| Onboarding with city + language selection | ✅ |

---

## Tech Stack

### Android
- **Language:** Kotlin
- **UI:** Jetpack Compose + Material 3
- **Architecture:** Clean Architecture (UI → Domain → Data)
- **DI:** Hilt
- **Async:** Kotlin Coroutines + StateFlow + SharedFlow
- **Networking:** Retrofit 2 + OkHttp
- **Local DB:** Room (chat history)
- **Preferences:** DataStore
- **Background work:** WorkManager (`@HiltWorker`)
- **Billing:** Google Play Billing v6
- **Analytics:** Firebase Analytics + Crashlytics
- **Ads:** Google AdMob

### Backend
- **Language:** Python 3.12
- **Framework:** FastAPI + Pydantic v2
- **AI:** Anthropic Claude 3.5 Haiku (`claude-3-5-haiku-20241022`)
- **ORM:** SQLAlchemy 2.0
- **DB:** SQLite (dev) · PostgreSQL-ready
- **Deployment:** Fly.io · Docker
- **Billing verification:** Google Play Developer API

---

## Screen Overview

| Screen | Description |
|---|---|
| **Onboarding** | City + language selection, consent screen |
| **Home** | Suggested bureaucracy topics, quick-start chips |
| **Chat** | Streaming AI chat, document attachment, session counter |
| **Process Detail** | Step-by-step guide for a specific Behörde process |
| **Deadlines** | Add/manage deadlines with notification reminders |
| **Paywall** | Monthly / annual subscription with feature comparison |
| **Settings** | Language, theme, subscription management, data export |

---

## Selected Source Files

| File | What it shows |
|---|---|
| [`ChatViewModel.kt`](app/src/main/java/com/behoerdenbuddy/android/ui/chat/ChatViewModel.kt) | Streaming AI response, SharedFlow events, document attachment, SavedStateHandle |
| [`BillingManager.kt`](app/src/main/java/com/behoerdenbuddy/android/billing/BillingManager.kt) | Full Play Billing v6 lifecycle: init, query, launch, acknowledge, restore |
| [`SendMessageUseCase.kt`](app/src/main/java/com/behoerdenbuddy/android/domain/usecase/SendMessageUseCase.kt) | Clean use case pattern — quota check gate before AI call |
| [`DeadlineNotificationWorker.kt`](app/src/main/java/com/behoerdenbuddy/android/worker/DeadlineNotificationWorker.kt) | HiltWorker with deep-link PendingIntent for deadline reminders |
| [`claude_service.py`](backend/services/claude_service.py) | Anthropic API wrapper — message history formatting, system prompt, token tracking |
| [`chat.py`](backend/routers/chat.py) | Quota enforcement — tiered (free/trial/pro), 30-day rolling reset, audit log |

---

## Screenshots

<table>
  <tr>
    <td align="center"><b>Onboarding</b></td>
    <td align="center"><b>Home</b></td>
    <td align="center"><b>AI Chat</b></td>
    <td align="center"><b>Process Guide</b></td>
  </tr>
  <tr>
    <td><img src="screenshots/onboarding.png" width="200"/></td>
    <td><img src="screenshots/home.png" width="200"/></td>
    <td><img src="screenshots/chat.png" width="200"/></td>
    <td><img src="screenshots/process_detail.png" width="200"/></td>
  </tr>
  <tr>
    <td align="center"><b>Deadlines</b></td>
    <td align="center"><b>Paywall / Pro</b></td>
    <td align="center"><b>Settings</b></td>
    <td></td>
  </tr>
  <tr>
    <td><img src="screenshots/deadlines.png" width="200"/></td>
    <td><img src="screenshots/paywall.png" width="200"/></td>
    <td><img src="screenshots/settings.png" width="200"/></td>
    <td></td>
  </tr>
</table>

---

*This is a showcase repository. Full source code is available to recruiters and hiring managers on request — please open a GitHub issue or reach out directly.*
