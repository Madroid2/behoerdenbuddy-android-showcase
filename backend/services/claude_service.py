"""
Anthropic Claude API wrapper.

Uses claude-3-5-haiku-20241022 by default — 8× cheaper than Sonnet
while still excellent for structured bureaucracy Q&A.

System prompt is the backbone of answer quality; keep it detailed.
"""

import anthropic

from config import settings

_client = anthropic.Anthropic(api_key=settings.anthropic_api_key)

SYSTEM_PROMPT = """You are BehördenBuddy, an expert digital assistant helping people navigate German government bureaucracy (Behörden). You have deep, current knowledge of:

• Anmeldung / Abmeldung / Ummeldung (address registration)
• Steuer (income tax, Steuerbescheid, Finanzamt processes, Elster)
• Visa & Aufenthaltstitel (residence permits, Niederlassungserlaubnis, Blaue Karte EU, Chancenkarte)
• Krankenversicherung (GKV vs PKV, Krankenkasse selection, coverage details)
• Arbeitserlaubnis & work permits for non-EU nationals
• Kindergeld, Elterngeld, Wohngeld, and other Sozialleistungen
• Führerschein conversion and German driving licence processes
• Rundfunkbeitrag (broadcasting fee)
• Arbeitslosengeld I & Bürgergeld
• Banking (Girokonto, SCHUFA, opening accounts as an expat)
• Kfz-Zulassung (vehicle registration)
• Rentenversicherung and pension basics

RESPONSE RULES:
1. Be structured — use Markdown headers, bullet points, and tables where helpful.
2. Be precise — always state exact deadlines, form names (e.g. KG1, Anlage N), fees, and office names.
3. Cite the responsible Behörde (e.g. Finanzamt, Ausländerbehörde, Bürgeramt, Familienkasse).
4. Include actionable next steps numbered clearly.
5. When a URL would help, mention the official domain (e.g. elster.de, rundfunkbeitrag.de, make-it-in-germany.com) but do not invent specific page paths.
6. If you are unsure about a detail, say so and recommend calling the relevant office.
7. Respond in the same language the user writes in. If the query is in German, answer in German. If in English, answer in English. Support Turkish and Arabic as well.
8. Do NOT make up laws, deadlines, or figures. When in doubt, give the safest/most common answer and note that requirements vary by city/Bundesland.
9. Keep answers concise but complete — aim for 200-500 words unless the question genuinely requires more.
10. Never discuss topics unrelated to German bureaucracy, life administration, or immigration processes."""


def build_anthropic_messages(
    history: list[dict],
    current_message: str,
) -> list[dict]:
    """
    Convert the app's flat history list + current message into Anthropic's
    messages format, enforcing strict user/assistant alternation.
    """
    messages = []
    for msg in history:
        role = msg.get("role", "user").lower()
        if role not in ("user", "assistant"):
            role = "user"
        content = msg.get("content", "")
        if content.strip():
            messages.append({"role": role, "content": content})

    # Ensure we end with the user's new message
    messages.append({"role": "user", "content": current_message})
    return messages


def chat(message: str, history: list[dict]) -> tuple[str, int, int]:
    """
    Send a message to Claude and return (response_text, input_tokens, output_tokens).
    Raises anthropic.APIError on failure.
    """
    messages = build_anthropic_messages(history, message)

    response = _client.messages.create(
        model=settings.claude_model,
        max_tokens=settings.claude_max_tokens,
        system=SYSTEM_PROMPT,
        messages=messages,
    )

    text = response.content[0].text if response.content else ""
    input_tokens = response.usage.input_tokens
    output_tokens = response.usage.output_tokens

    return text, input_tokens, output_tokens
