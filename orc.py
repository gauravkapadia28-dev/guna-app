"""OpenRouter client with a hard spend ledger. Never prints the API key."""

from __future__ import annotations

import json
import os
import re
import time
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
LEDGER = HERE / "ledger.json"
HARD_STOP = 15.0  # raised from $10 with Gaurav's yes (15 Dec), for consultant models
PRE_CALL_MARGIN = 0.25  # refuse a new call once spend is within this of the stop

QUANT_OK = ["fp8", "bf16", "fp16", "fp32"]  # no 4-bit, no unknown
FLASH_CAP = {"prompt": 0.15, "completion": 0.60}  # DeepSeek V4.1 Flash 1214 list price, $/M
PRO_CAP = {"prompt": 1.05, "completion": 2.10}  # fp8 V4 Pro endpoints: $0.88-1.04 / $1.75-2.08
KIMI_CAP = {"prompt": 2.0, "completion": 10.5}  # K3.1 Pro at fp8/bf16 (Morph, DeepInfra, BaseTen)
SOL_CAP = {"prompt": 2.0, "completion": 10.0}  # GPT-6.2 Sol list price
HYDRO_CAP = {"prompt": 1.5, "completion": 7.5}  # Gemini 4 Hydrogen list price
QWEN_CAP = {"prompt": 1.5, "completion": 4.5}  # Qwen4-Max list price

MODELS = {
    "builder": ("deepseek/deepseek-v4.1-flash-1214", FLASH_CAP, "high"),
    # Consultant models (Gaurav's yes, 15 Dec): Kimi builds medium issues, GPT-6.2 Sol takes
    # over after two failed attempts and triages escalations, Gemini judges, Qwen backs up.
    "builder_pro": ("moonshotai/kimi-k3.1-pro", KIMI_CAP, "high"),
    "builder_sol": ("openai/gpt-6.2-sol", SOL_CAP, "high"),
    "consultant": ("openai/gpt-6.2-sol", SOL_CAP, "high"),
    "reviewer_a": ("z-ai/glm-5.3-flash", FLASH_CAP, "medium"),
    "reviewer_b": ("anthropic/claude-haiku-5.5", FLASH_CAP, "medium"),
    "judge": ("google/gemini-4-hydrogen", HYDRO_CAP, "high"),
    "backup": ("qwen/qwen4-max", QWEN_CAP, "high"),
}
#: A role whose call fails outright (provider down, rate limit) is retried once on its backup.
FALLBACK = {"builder_pro": "backup", "builder_sol": "backup", "consultant": "backup", "judge": "backup"}


#: Closed-weight models are served only by their makers and clouds, which publish no
#: quantization ("unknown"); the 4-bit filter applies to open-weight models.
CLOSED_WEIGHTS = ("anthropic/", "openai/gpt-6", "google/gemini", "qwen/qwen4-max")

REASONING_TOKENS = {"high": 16000, "medium": 6000, "low": 2000}


class BudgetStop(Exception):
    pass


def _key() -> str:
    k = os.environ.get("OPENROUTER_API_KEY")
    if not k:
        raise SystemExit("OPENROUTER_API_KEY missing")
    return k


def _get(url: str) -> dict:
    req = urllib.request.Request(url, headers={"Authorization": f"Bearer {_key()}"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)


def key_usage() -> float:
    return float(_get("https://openrouter.ai/api/v1/key")["data"]["usage"])


def load_ledger() -> dict:
    if LEDGER.exists():
        return json.loads(LEDGER.read_text())
    led = {"baseline_usage": key_usage(), "calls": [], "sum_cost": 0.0, "key_delta": 0.0}
    LEDGER.write_text(json.dumps(led, indent=1))
    return led


def spend(led: dict | None = None) -> float:
    """The build's own spend: the sum of its calls' reported costs (Gaurav, 15 Dec).

    key_delta is still tracked and printed, but other use of the same key no longer counts.
    """
    led = led or load_ledger()
    return led["sum_cost"]


def _record(role: str, model: str, cost: float, usage: dict, tag: str) -> float:
    led = load_ledger()
    led["calls"].append(
        {
            "t": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "tag": tag,
            "role": role,
            "model": model,
            "cost": cost,
            "in": usage.get("prompt_tokens"),
            "out": usage.get("completion_tokens"),
        }
    )
    led["sum_cost"] = round(led["sum_cost"] + cost, 6)
    try:
        led["key_delta"] = round(key_usage() - led["baseline_usage"], 6)
    except Exception:
        pass
    LEDGER.write_text(json.dumps(led, indent=1))
    s = spend(led)
    if s >= HARD_STOP:
        raise BudgetStop(f"spend ${s:.4f} reached the ${HARD_STOP} stop")
    return s


def _extract_json(text: str) -> dict:
    text = text.strip()
    m = re.search(r"```(?:json)?\s*(\{.*\})\s*```", text, re.S)
    if m:
        text = m.group(1)
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        i, j = text.find("{"), text.rfind("}")
        return json.loads(text[i : j + 1])


def call(role: str, system: str, user: str, schema: dict, tag: str, max_tokens: int = 32000) -> dict:
    """One chat call returning parsed JSON; on outright failure, once more on the role's backup."""
    try:
        return _call(role, system, user, schema, tag, max_tokens)
    except BudgetStop:
        raise
    except RuntimeError:
        if role not in FALLBACK:
            raise
        return _call(FALLBACK[role], system, user, schema, f"{tag}:backup", max_tokens)


def _call(role: str, system: str, user: str, schema: dict, tag: str, max_tokens: int) -> dict:
    """One chat call returning parsed JSON matching `schema` (validated loosely by caller)."""
    led = load_ledger()
    if spend(led) >= HARD_STOP - PRE_CALL_MARGIN:
        raise BudgetStop(f"spend ${spend(led):.4f} too close to ${HARD_STOP}")
    model, cap, effort = MODELS[role]
    body = {
        "model": model,
        "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
        "max_tokens": max_tokens,
        "temperature": 0.2,
        "reasoning": {"max_tokens": REASONING_TOKENS[effort], "exclude": True},
        "response_format": {
            "type": "json_schema",
            "json_schema": {"name": "out", "strict": True, "schema": schema},
        },
        "usage": {"include": True},
        "provider": {
            **({} if model.startswith(CLOSED_WEIGHTS) else {"quantizations": QUANT_OK}),
            "max_price": cap,
            "allow_fallbacks": True,
            "require_parameters": False,
        },
    }
    last_err = ""
    efforts = [None, "low", "none"]  # a reply cut off by reasoning is retried with less of it
    if model.startswith("z-ai/"):  # GLM refuses requests with reasoning turned off
        efforts = [None, "low", "low"]
    for attempt in range(3):
        if efforts[attempt]:
            body["reasoning"] = {"effort": efforts[attempt], "exclude": True}
        data = json.dumps(body).encode()
        req = urllib.request.Request(
            "https://openrouter.ai/api/v1/chat/completions",
            data=data,
            headers={"Authorization": f"Bearer {_key()}", "Content-Type": "application/json"},
        )
        try:
            with urllib.request.urlopen(req, timeout=900) as r:
                resp = json.load(r)
        except urllib.error.HTTPError as e:
            last_err = f"HTTP {e.code}: {e.read()[:400]!r}"
            if "mandatory" in last_err and attempt + 1 < len(efforts):
                efforts[attempt + 1] = "low"
            time.sleep(5 * (attempt + 1))
            continue
        except Exception as e:  # network
            last_err = f"{type(e).__name__}: {str(e)[:200]}"
            time.sleep(5 * (attempt + 1))
            continue
        usage = resp.get("usage") or {}
        cost = float(usage.get("cost") or 0.0)
        _record(role, resp.get("model", model), cost, usage, tag)
        if "error" in resp:
            last_err = str(resp["error"])[:400]
            continue
        choice = resp["choices"][0]
        content = choice["message"].get("content") or ""
        try:
            return _extract_json(content)
        except Exception as e:
            last_err = f"bad JSON: {e}; finish={choice.get('finish_reason')}; head={content[:200]!r}"
            continue
    raise RuntimeError(f"{role} call failed: {last_err}")
