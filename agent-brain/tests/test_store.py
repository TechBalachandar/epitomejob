"""RagStore tests with a fake psycopg connection (no Postgres)."""

import pytest

from app.rag.store import RagStore, format_embedding
from tests.fakes import JOB_ID, RESUME_ID, FakeConnection


def test_format_embedding_requires_768_dims() -> None:
    assert format_embedding([0.0] * 768) == "[" + ",".join(["0.0"] * 768) + "]"
    with pytest.raises(ValueError):
        format_embedding([0.0] * 3)


def test_replace_document_deletes_then_inserts_in_one_transaction() -> None:
    conn = FakeConnection()
    store = RagStore("postgresql://unused", connection_factory=lambda: conn)
    count = store.replace_document("job", JOB_ID, [(0, "chunk A"), (1, "chunk B")], [[0.01] * 768, [0.02] * 768], {})
    assert count == 2
    assert conn.committed is True
    assert conn.closed is True
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert sqls[0].startswith("DELETE FROM rag.documents")
    assert sqls[1].startswith("INSERT INTO rag.documents")
    assert sqls[2].startswith("INSERT INTO rag.documents")


def test_replace_document_rejects_mismatched_embeddings() -> None:
    store = RagStore("postgresql://unused", connection_factory=FakeConnection)
    with pytest.raises(ValueError):
        store.replace_document("job", JOB_ID, [(0, "a")], [], {})


def test_query_hybrid_fuses_vector_and_lexical_with_rrf() -> None:
    conn = FakeConnection()
    store = RagStore("postgresql://unused", connection_factory=lambda: conn)
    chunks = store.query_hybrid("java developer", [0.01] * 768, top_k=5, resume_ids=frozenset({RESUME_ID}))
    # Vector list: [job#0, resume#0]; lexical list: [resume#0].
    # resume#0 fused = 1/62 + 1/61 (highest); job#0 = 1/61.
    assert [c.doc_id for c in chunks] == [f"resume:{RESUME_ID}", f"job:{JOB_ID}"]
    assert chunks[0].score == round(1 / 62 + 1 / 61, 4)
    assert chunks[1].score == round(1 / 61, 4)
    assert chunks[0].source == "resume"
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("embedding <=>" in s for s in sqls)
    assert any("plainto_tsquery" in s for s in sqls)


def test_query_hybrid_scopes_resumes_to_allowed_ids() -> None:
    """P0 tenant isolation: both queries must restrict resume chunks to the
    caller's own resume ids; job chunks stay public. The ownership
    predicate is in the SQL, so a caller can never see another user's
    resume even if the embedding/lexical match is perfect."""
    conn = FakeConnection()
    store = RagStore("postgresql://unused", connection_factory=lambda: conn)
    store.query_hybrid("java developer", [0.01] * 768, top_k=5, resume_ids=frozenset({RESUME_ID}))
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert len(sqls) == 2
    for sql in sqls:
        assert "owner_type = 'job'" in sql
        assert "owner_type = 'resume' AND owner_id = ANY(%s::text[])" in sql
    # The allowed resume id is passed as a parameter to both queries.
    params = [p for _, p in conn.cursor_obj.executed]
    first = params[0]
    second = params[1]
    assert first is not None and first[0] == [RESUME_ID]
    assert second is not None and second[1] == [RESUME_ID]


def test_query_hybrid_with_no_resume_ids_is_job_only() -> None:
    """Fail closed: with no resume ids (or None), the SQL still carries the
    ownership predicate and the parameter list is empty, so only public
    job chunks can match — another user's resume is never returned."""
    for resume_ids in (None, frozenset()):
        conn = FakeConnection()
        store = RagStore("postgresql://unused", connection_factory=lambda conn=conn: conn)
        store.query_hybrid("java developer", [0.01] * 768, top_k=5, resume_ids=resume_ids)
        sqls = [s for s, _ in conn.cursor_obj.executed]
        assert len(sqls) == 2
        for sql in sqls:
            assert "owner_type = 'job'" in sql
            assert "owner_id = ANY(%s::text[])" in sql
        params = [p for _, p in conn.cursor_obj.executed]
        first = params[0]
        second = params[1]
        assert first is not None and first[0] == []
        assert second is not None and second[1] == []
