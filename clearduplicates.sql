
# SHS — Phase 3C: Final Pilot Configuration Validation

We have reviewed your multilingual embedding assessment.

I agree with the proposed architecture:
- Existing MemPalace: MiniLM, unchanged.
- New SHS documentation pilot: EmbeddingGemma.
- Both indexes must remain independent.

Before implementation, verify these points.

## 1. Index isolation

Your previous proposal uses MEMPALACE_HOME.

Check the installed MemPalace 3.10.0 CLI and source code
to verify whether this variable is actually supported.

Also investigate:
- --palace
- MEMPALACE_PALACE_PATH
- Per-palace embedding model configuration

Recommend the safest method for selecting the pilot index.

Prove that every proposed pilot command will target only
the new index and cannot modify the existing 7,587 entries.

## 2. Multilingual test documents

Identify a suitable approved document containing actual
French-language business rules.

Do not assume the language from its filename.

Propose a test using:
- One English document.
- One genuinely French document.

Do not extract document contents yet.

## 3. Embedding model

Verify EmbeddingGemma compatibility with the installed
MemPalace version.

Confirm:
- Required dependencies.
- Model download requirements.
- Expected CPU and memory usage.
- Local inference.
- Model configuration isolation.
- No changes to the existing MiniLM index.

## 4. Source traceability

Design a persistent staging mechanism that preserves:
- Original source path.
- Original filename.
- File hash.
- Document version when available.
- Chunk-to-source relationships.

The original OneDrive files must remain unchanged.

## 5. Security

Verify that installation, extraction, indexing, storage,
and subsequent retrieval comply with corporate policy.

Distinguish local embedding inference from sending
retrieved document text to Claude.

## Deliverable

Provide the corrected pilot architecture and exact proposed
commands, with the expected effect of each command.

This remains READ-ONLY.

Do not install packages, download models, extract documents,
create indexes, modify configuration or execute the pilot.

Wait for approval.
