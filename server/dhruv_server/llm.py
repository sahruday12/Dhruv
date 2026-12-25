"""Gemini via the REST generateContent endpoint with JSON-schema structured output.

REST rather than an SDK: it is one small, stable HTTP call, and the key stays in this process only.
Models are tried in order: if one is overloaded (429/5xx) or too slow, the next one is used.
"""

from __future__ import annotations

import base64
import copy
import json
import logging
from typing import Any, Protocol

import httpx

API = "https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
RETRYABLE = {429, 500, 502, 503, 504}

log = logging.getLogger("dhruv.llm")


class LlmError(RuntimeError):
    def __init__(self, message: str, retryable: bool = False):
        super().__init__(message)
        self.retryable = retryable


class Llm(Protocol):
    async def generate_json(self, system: str, user: str, schema: dict[str, Any]) -> str: ...

    async def transcribe(self, wav: bytes) -> str: ...


TRANSCRIBE_PROMPT = (
    "Transcribe this short English voice clip verbatim. Output only the spoken words in lower case, "
    "without punctuation or commentary. Output nothing if there is no speech."
)


class GeminiLlm:
    def __init__(self, api_key: str, models: list[str], timeout_s: float = 20.0):
        if not api_key:
            raise LlmError("GEMINI_API_KEY is not set on the server.")
        if not models:
            raise LlmError("No Gemini model configured (GEMINI_MODEL).")
        self._key = api_key
        self.models = models
        self._timeout = timeout_s

    async def generate_json(self, system: str, user: str, schema: dict[str, Any]) -> str:
        return await self._each_model(lambda client, model: self._generate(client, model, system, user, schema))

    async def transcribe(self, wav: bytes) -> str:
        """Fallback transcription for the voice challenge, when the phone's recognizer can't read recorded audio."""
        body = {
            "contents": [{"role": "user", "parts": [
                {"inlineData": {"mimeType": "audio/wav", "data": base64.b64encode(wav).decode()}},
                {"text": TRANSCRIBE_PROMPT},
            ]}],
            "generationConfig": {"temperature": 0},
        }

        async def call(client: httpx.AsyncClient, model: str) -> str:
            resp = await self._post(client, model, body)
            return self._text(resp)

        return (await self._each_model(call)).strip()

    async def _each_model(self, call) -> str:
        errors = []
        async with httpx.AsyncClient(timeout=self._timeout) as client:
            for model in self.models:
                try:
                    return await call(client, model)
                except LlmError as e:
                    errors.append(f"{model}: {e}")
                    if not e.retryable:
                        break
                    log.warning("Gemini model %s unavailable (%s); trying the next one", model, e)
        raise LlmError("; ".join(errors))

    async def _generate(self, client: httpx.AsyncClient, model: str, system: str, user: str,
                        schema: dict[str, Any]) -> str:
        body: dict[str, Any] = {
            "systemInstruction": {"parts": [{"text": system}]},
            "contents": [{"role": "user", "parts": [{"text": user}]}],
            "generationConfig": {"responseMimeType": "application/json", "responseJsonSchema": schema, "temperature": 0},
        }
        resp = await self._post(client, model, body)
        if resp.status_code == 400 and "responseJsonSchema" in resp.text:
            # Older API surface: plain JSON mode with the schema stated in the prompt.
            body = copy.deepcopy(body)
            del body["generationConfig"]["responseJsonSchema"]
            body["systemInstruction"]["parts"][0]["text"] = system + "\nJSON schema to follow exactly:\n" + json.dumps(schema)
            resp = await self._post(client, model, body)
        return self._text(resp)

    @staticmethod
    def _text(resp: httpx.Response) -> str:
        if resp.status_code != 200:
            raise LlmError(f"HTTP {resp.status_code}: {_error_message(resp)}", retryable=resp.status_code in RETRYABLE)
        try:
            parts = resp.json()["candidates"][0]["content"]["parts"]
            return "".join(p.get("text", "") for p in parts)
        except (KeyError, IndexError, ValueError) as e:
            raise LlmError(f"Unexpected Gemini response: {resp.text[:300]}", retryable=True) from e

    async def _post(self, client: httpx.AsyncClient, model: str, body: dict[str, Any]) -> httpx.Response:
        try:
            return await client.post(
                API.format(model=model),
                headers={"x-goog-api-key": self._key, "Content-Type": "application/json"},
                json=body,
            )
        except httpx.TimeoutException as e:
            raise LlmError(f"timed out after {self._timeout:.0f}s", retryable=True) from e
        except httpx.HTTPError as e:
            raise LlmError(f"could not reach Gemini ({type(e).__name__}: {e or 'no details'})", retryable=True) from e


def _error_message(resp: httpx.Response) -> str:
    try:
        return resp.json()["error"]["message"]
    except (ValueError, KeyError, TypeError):
        return resp.text[:300]
