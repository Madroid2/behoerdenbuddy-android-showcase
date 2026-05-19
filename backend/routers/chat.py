"""
POST /v1/chat

Receives the user's message + conversation history, checks the device's
session quota, calls Claude, logs the usage, and returns the response.

Session quota logic (mirrors Android SubscriptionRepositoryImpl):
  PRO   → unlimited
  TRIAL → TRIAL_CAP total sessions
  FREE  → FREE_MONTHLY_SESSION_CAP per rolling 30-day window
"""

import logging
import uuid
from datetime import datetime, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy.orm import Session

from config import settings
from database import get_db
from models import ChatSession, Device
from schemas import ChatRequest, ChatResponse
from services import claude_service

logger = logging.getLogger(__name__)
router = APIRouter()


def _get_or_create_device(db: Session, device_id: str) -> Device:
    device = db.query(Device).filter(Device.device_id == device_id).first()
    if not device:
        device = Device(device_id=device_id)
        db.add(device)
        db.commit()
        db.refresh(device)
    return device


def _reset_monthly_if_needed(db: Session, device: Device) -> None:
    """Reset the monthly session counter if 30 days have passed."""
    now = datetime.now(timezone.utc)
    reset_at = device.monthly_reset_at
    if reset_at.tzinfo is None:
        reset_at = reset_at.replace(tzinfo=timezone.utc)
    if now - reset_at > timedelta(days=30):
        device.monthly_sessions_used = 0
        device.monthly_reset_at = now
        db.commit()


def _check_quota(device: Device) -> None:
    """Raise 429 if the device has exhausted its quota."""
    tier = device.tier

    if tier == "pro":
        return  # unlimited

    if tier == "trial":
        if device.trial_sessions_used >= settings.trial_total_session_cap:
            raise HTTPException(
                status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                detail={
                    "code": "trial_cap_reached",
                    "message": "Trial session limit reached. Please upgrade to Pro.",
                },
            )
        return

    # FREE tier
    if device.monthly_sessions_used >= settings.free_monthly_session_cap:
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail={
                "code": "monthly_cap_reached",
                "message": "Monthly free session limit reached. Upgrade to Pro for unlimited access.",
            },
        )


@router.post("/chat", response_model=ChatResponse)
def send_message(request: ChatRequest, db: Session = Depends(get_db)):
    device = _get_or_create_device(db, request.device_id)
    _reset_monthly_if_needed(db, device)
    _check_quota(device)

    # ── Call Claude ──────────────────────────────────────────────────────────
    history = [{"role": m.role, "content": m.content} for m in request.history]
    try:
        reply, input_tokens, output_tokens = claude_service.chat(request.message, history)
    except Exception as exc:
        logger.error("Claude API error: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail={"code": "ai_error", "message": "AI service temporarily unavailable. Please try again."},
        )

    # ── Increment session counter ────────────────────────────────────────────
    session_id = str(uuid.uuid4())

    if device.tier == "trial":
        device.trial_sessions_used += 1
    elif device.tier == "free":
        device.monthly_sessions_used += 1
    # pro: no increment needed

    # ── Audit log ────────────────────────────────────────────────────────────
    log = ChatSession(
        device_id=request.device_id,
        session_type=device.tier,
        input_tokens=input_tokens,
        output_tokens=output_tokens,
    )
    db.add(log)
    db.commit()

    return ChatResponse(message=reply, session_id=session_id)
