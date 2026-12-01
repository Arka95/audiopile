"""Classify download failures and apply a bounded, strategy-aware retry policy."""

from collections.abc import Callable
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
import re
from time import sleep
from typing import Generic, TypeVar


MAX_ATTEMPTS = 3
ResultType = TypeVar("ResultType")


class ErrorCode(str, Enum):
    """Stable failure codes exposed in per-song results."""

    NO_MATCH = "no_match"
    INVALID_SOURCE = "invalid_source"
    AUTH_REQUIRED = "auth_required"
    ACCESS_DENIED = "access_denied"
    RATE_LIMITED = "rate_limited"
    TRANSIENT = "transient"
    FILE_LOCKED = "file_locked"
    TOOL_MISSING = "tool_missing"
    INVALID_INPUT = "invalid_input"
    UNKNOWN = "unknown"


class RetryStrategy(str, Enum):
    """Recovery actions selected by failure code, independent of downloader I/O."""

    SEARCH = "search_fallback"
    REDOWNLOAD = "fresh_download"
    BACKOFF = "backoff"
    STOP = "stop"


STRATEGIES = {
    ErrorCode.NO_MATCH: RetryStrategy.SEARCH,
    ErrorCode.AUTH_REQUIRED: RetryStrategy.SEARCH,
    ErrorCode.INVALID_SOURCE: RetryStrategy.REDOWNLOAD,
    ErrorCode.TRANSIENT: RetryStrategy.BACKOFF,
    ErrorCode.FILE_LOCKED: RetryStrategy.BACKOFF,
}


class DownloadFailure(RuntimeError):
    """Carry a classified error, original return code and optional failed source."""

    def __init__(
        self, code: ErrorCode, message: str, return_code: int | None = None,
        source_path: Path | None = None,
    ):
        """Retain structured failure metadata alongside the existing error message.
        Source paths are used only for precisely scoped recovery of invalid audio.
        """
        super().__init__(message)
        self.code = code
        self.return_code = return_code
        self.source_path = source_path


@dataclass(frozen=True)
class RetryOutcome(Generic[ResultType]):
    """Result or terminal failure with the actual number of attempted operations."""

    value: ResultType | None
    attempts: int
    failure: DownloadFailure | None = None


def classify_failure(error: Exception) -> DownloadFailure:
    """Prefer structured HTTP/process codes and causes over wrapped error text.
    Message matching handles yt-dlp failures without a machine-readable subtype.
    """
    if isinstance(error, DownloadFailure):
        return error
    causes = []
    current = error
    while isinstance(current, Exception) and current not in causes and len(causes) < 8:
        if isinstance(current, DownloadFailure):
            return current
        causes.append(current)
        nested = getattr(current, "exc_info", None)
        current = (
            nested[1] if isinstance(nested, tuple) and len(nested) > 1 and nested[1]
            else current.__cause__ or current.__context__
        )
    message = " ".join(str(item) for item in causes).casefold()
    status = next((
        value for item in causes
        for value in (getattr(item, "status", None), getattr(item, "code", None))
        if isinstance(value, int) and 100 <= value <= 599
    ), None)
    if status is None:
        match = re.search(r"\bhttp(?: error)?\s+(\d{3})\b", message)
        status = int(match[1]) if match else None
    return_code = next((
        item.returncode for item in causes if isinstance(getattr(item, "returncode", None), int)
    ), status)
    if status == 401 or any(text in message for text in (
        "confirm your age", "sign in", "login required",
    )):
        code = ErrorCode.AUTH_REQUIRED
    elif status == 429 or "http error 429" in message or "too many requests" in message:
        code = ErrorCode.RATE_LIMITED
    elif status == 403 or "http error 403" in message or "private video" in message:
        code = ErrorCode.ACCESS_DENIED
    elif any(isinstance(item, FileNotFoundError) for item in causes) or any(
        text in message for text in ("ffmpeg not found", "ffmpeg and ffprobe not found", "ffprobe and ffmpeg not found")
    ):
        code = ErrorCode.TOOL_MISSING
    elif any(text in message for text in (
        "unable to obtain file audio codec", "moov atom not found",
        "invalid data found when processing input",
    )):
        code = ErrorCode.INVALID_SOURCE
    elif any(getattr(item, "winerror", None) in (32, 33) for item in causes):
        code = ErrorCode.FILE_LOCKED
    elif status in (408, 500, 502, 503, 504) or any(
        isinstance(item, (TimeoutError, ConnectionError)) for item in causes
    ) or any(text in message for text in (
        "timed out", "connection reset", "connection refused", "temporary failure",
        "remote end closed", "network is unreachable",
    )):
        code = ErrorCode.TRANSIENT
    elif isinstance(error, ValueError):
        code = ErrorCode.INVALID_INPUT
    else:
        code = ErrorCode.UNKNOWN
    return DownloadFailure(code, str(error), return_code)


class RetryHandler:
    """Run an operation at most three times, dispatching recovery by failure code."""

    def __init__(self, max_attempts: int = MAX_ATTEMPTS):
        """Validate a total-attempt budget capped at three, including the first call.
        Smaller budgets allow callers to opt out of some or all retries.
        """
        if not isinstance(max_attempts, int) or not 1 <= max_attempts <= MAX_ATTEMPTS:
            raise ValueError(f"max_attempts must be an integer from 1 to {MAX_ATTEMPTS}.")
        self.max_attempts = max_attempts

    def run(
        self, operation: Callable[[], ResultType],
        recover: Callable[[RetryStrategy, DownloadFailure], bool],
    ) -> RetryOutcome[ResultType]:
        """Run one shared attempt budget across lookup, download and recovery.
        Stop terminal failures immediately; back off only for transient failures.
        """
        for attempt in range(1, self.max_attempts + 1):
            try:
                return RetryOutcome(operation(), attempt)
            except Exception as error:
                failure = classify_failure(error)
            strategy = STRATEGIES.get(failure.code, RetryStrategy.STOP)
            if attempt == self.max_attempts or strategy is RetryStrategy.STOP:
                return RetryOutcome(None, attempt, failure)
            try:
                if not recover(strategy, failure):
                    return RetryOutcome(None, attempt, failure)
            except Exception as error:
                return RetryOutcome(None, attempt, classify_failure(error))
            if strategy is RetryStrategy.BACKOFF:
                sleep(0.5 * 2 ** (attempt - 1))
        raise AssertionError("Retry budget was not exhausted.")
