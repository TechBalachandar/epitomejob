"""EpitomeJob W3 agent-brain — environment settings.

Contract: W3-API-CONTRACT.md §10. Every variable has a localhost default so
the service runs on the Mac with no env file at all. No cloud LLM key, no
LangSmith key — LANGSMITH_ENABLED is false by default and never required.
"""

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """All agent-brain settings (contract §10)."""

    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    agent_brain_port: int = 8000
    java_base_url: str = "http://localhost:8080"
    ollama_base_url: str = "http://localhost:11434"
    ollama_chat_model: str = "llama3.1:8b"
    # Co-Pilot (Resume Builder / cover letters) uses its own model so a
    # long multi-option generation can run on a small, fast model instead
    # of the 8B chat model. On a CPU-only Mac the 8B model writes ~5 tok/s,
    # so 3-5 full letters take 5-9 min and always blow the 120s timeout.
    # The 1.5B model writes ~14 tok/s, so 2 letters fit in ~80s.
    # Defaults to the chat model; override via OLLAMA_COPILOT_MODEL.
    ollama_copilot_model: str = "llama3.1:8b"
    ollama_embed_model: str = "nomic-embed-text"
    ollama_timeout_s: float = 120.0
    database_url: str = "postgresql://epitomejob:epitomejob-dev@localhost:5432/epitomejob"
    temporal_address: str = "localhost:7233"
    temporal_enabled: bool = True
    langsmith_enabled: bool = False
    # Token vault (Gate 1, P1): dedicated Fernet key (base64 urlsafe
    # 32-byte key, generate with `python -c "from cryptography.fernet
    # import Fernet; print(Fernet.generate_key().decode())"`) used to
    # encrypt tokens at rest in vault.tokens. REQUIRED — encryption is
    # mandatory and there is no plaintext mode: with no key (or an
    # invalid key) the vault refuses to construct and the API/worker
    # refuse to start. Deliberately NOT derived from APP_JWT_SECRET:
    # agent-brain never receives the JWT signing secret (sharing it
    # would let a compromise of this service mint JWTs).
    token_vault_key: str | None = None
    # /chat request ledger (Gate 1, P0): rows older than this are purged
    # at startup. A request id is only ever replayed within minutes of
    # the first attempt, so 7 days is generous.
    chat_request_retention_days: int = 7


settings = Settings()
